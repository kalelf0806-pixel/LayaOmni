package com.bennoura.laya.cognition

import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SqliteKnowledgeRepositoriesTest {
    @Test
    fun lexiconRepositoryUsesMorphologyIndexesProfilesAndAccentInsensitiveFts() {
        val connection = lexiconDatabase()
        val database = SqliteReadOnlyDatabase(connection)
        val repository = SqliteLexiconRepository(database)

        val morphology = repository.searchMorphology("abeille")
        assertEquals(1, morphology.size)
        assertEquals("abeille", morphology.single().lemma)
        assertEquals("abɛj", morphology.single().ipa)
        assertEquals("NOM", morphology.single().grammaticalCategory)
        assertEquals("abeille", repository.searchLexicalRecords("abeille").single().surfaceForm)
        assertEquals("ABOVE", repository.searchLexicalRecords("sur").single().projection?.primitiveId)
        assertEquals("MAX", repository.searchLexicalRecords("maximum").single().projection?.primitiveId)

        val profile = repository.psycholinguisticProfile("forêt")
        assertNotNull(profile)
        assertEquals(4.2, profile.concreteness)
        assertEquals(0.7, profile.valence)
        assertEquals(3.1, profile.arousal)
        assertEquals(4.0, profile.sensoryExperience)
        assertEquals(82.0, profile.familiarity)
        assertEquals(45.0, profile.auditoryStrength)
        assertEquals(91.0, profile.visualStrength)
        assertEquals(listOf("bois", "écosystème"), profile.associations)

        val semantic = repository.searchSemanticAssociations("ecosysteme")
        assertEquals("forêt", semantic.single().profile.word)
        assertTrue(semantic.single().matchedText.contains("écosystème"))
        assertTrue(repository.searchSemanticAssociations("FORET").any { it.profile.word == "forêt" })
        assertTrue(repository.searchSemanticAssociations("\" OR * MATCH").size <= 1)

        val blockedWrite = runCatching {
            connection.createStatement().use { it.executeUpdate("INSERT INTO lexique(mot) VALUES ('interdit')") }
        }
        assertTrue(blockedWrite.isFailure, "query_only must reject writes")
        database.close()
        connection.close()
    }

    @Test
    fun romeRepositoryHydratesStableOccupationAndNeverApprovesCompetencies() {
        val connection = romeDatabase()
        val database = SqliteReadOnlyDatabase(connection)
        val repository = SqliteRomeRepository(database)
        val importedAt = Instant.parse("2026-12-11T12:00:00Z")

        val first = repository.occupationByCode("M1805", importedAt)
        val second = repository.occupationByCode("M1805", importedAt)
        assertNotNull(first)
        assertNotNull(second)
        assertEquals("M1805", first.romeCode)
        assertEquals(first.concept.id, second.concept.id)
        assertEquals(first.competencies.map { it.id }, second.competencies.map { it.id })
        assertEquals("Développeur / Développeuse informatique", first.concept.labels.getValue("fr"))
        assertTrue(first.concept.externalUris.getValue("rome").startsWith("urn:rome:v463:"))
        assertTrue(first.concept.definitions.getValue("fr").contains("Transition numérique"))
        assertTrue(first.concept.definitions.getValue("fr").contains("Algorithmique"))

        val competency = first.competencies.single()
        assertEquals("Programmer une application", competency.name)
        assertEquals(CompetencyApprovalStatus.DRAFT, competency.approvalStatus)
        assertEquals(listOf(CompetencyTestOutcome.NOT_RUN), competency.validationTests.map { it.outcome })
        assertTrue(competency.conceptIds.contains(first.concept.id))
        assertTrue(competency.preconditions.contains("Atelier informatique"))
        assertTrue(competency.preconditions.contains("lieu"))
        assertTrue(competency.requiredResources.contains("Environnement de développement"))
        assertTrue(competency.risks.contains("Erreur de configuration pouvant exposer des données"))

        val hits = repository.search("développeur informatique")
        assertTrue(hits.any { it.entityType == "metier" && it.referenceCode == "M1805" })
        val tolerantHits = repository.search("développeur termeinexistant")
        assertTrue(tolerantHits.any { it.referenceCode == "M1805" })
        val competencyHits = repository.search("programmer application")
        assertTrue(competencyHits.any { it.entityType == "competence" && it.referenceCode == "42" })
        assertNull(repository.occupationByCode("NOT_A_CODE", importedAt))

        database.close()
        connection.close()
    }

    @Test
    fun lexiconSearchFallsBackToRelationalSqlWhenFts5IsUnavailable() {
        val connection = lexiconDatabase(includeFts = false)
        val database = SqliteReadOnlyDatabase(connection)
        try {
            val repository = SqliteLexiconRepository(database)
            val hits = repository.searchSemanticAssociations("écosystème")
            assertEquals(1, hits.size)
            assertEquals("forêt", hits.single().profile.word)
            assertTrue(hits.single().matchedText.contains("écosystème"))
        } finally {
            database.close()
            connection.close()
        }
    }

    @Test
    fun romeSearchFallsBackToRelationalSqlWhenFts5IsUnavailable() {
        val connection = romeDatabase(includeFts = false)
        val database = SqliteReadOnlyDatabase(connection)
        try {
            val repository = SqliteRomeRepository(database)
            val hits = repository.search("développeur")
            assertTrue(hits.any { it.entityType == "metier" && it.referenceCode == "M1805" })
            assertTrue(hits.any { it.entityType == "appellation" && it.title == "Développeur informatique" })
        } finally {
            database.close()
            connection.close()
        }
    }

    @Test
    fun malformedRomeJsonFailsClosedInsteadOfSilentlyDroppingSafetyMetadata() {
        val connection = romeDatabase()
        connection.createStatement().use { statement ->
            statement.executeUpdate("UPDATE metiers SET contextes_json = '{' WHERE code_rome = 'M1805'")
        }
        val repository = SqliteRomeRepository(SqliteReadOnlyDatabase(connection))
        assertFailsWith<IllegalArgumentException> {
            repository.occupationByCode("M1805", Instant.parse("2026-12-11T12:00:00Z"))
        }
        connection.close()
    }

    @Test
    fun oversizedRomeJsonFailsClosedBeforeTreeParsing() {
        val connection = romeDatabase()
        connection.createStatement().use { statement ->
            statement.executeUpdate(
                "UPDATE metiers SET contextes_json = '" + "x".repeat(1_025) + "' WHERE code_rome = 'M1805'"
            )
        }
        val repository = SqliteRomeRepository(
            SqliteReadOnlyDatabase(connection),
            RomeRepositoryConfig(maximumJsonCharacters = 1_024)
        )

        assertFailsWith<IllegalArgumentException> {
            repository.occupationByCode("M1805", Instant.parse("2026-12-11T12:00:00Z"))
        }
        connection.close()
    }

    @Test
    fun fileBackedReadOnlyOpenSupportsPathsWithSpacesAndRejectsWrites() {
        val directory = java.nio.file.Files.createTempDirectory("laya sqlite audit ")
        val path = directory.resolve("lexicon database.db")
        DriverManager.getConnection("jdbc:sqlite:" + path).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE TABLE sample (value TEXT)")
                statement.execute("INSERT INTO sample(value) VALUES ('readable')")
            }
        }

        val database = SqliteReadOnlyDatabase.openReadOnly(path)
        try {
            assertEquals("readable", database.queryOne("SELECT value FROM sample")?.string("value"))
            assertTrue(runCatching { database.query("INSERT INTO sample(value) VALUES ('blocked')") }.isFailure)
        } finally {
            database.close()
            java.nio.file.Files.deleteIfExists(path)
            java.nio.file.Files.deleteIfExists(directory)
        }
    }

    @Test
    fun ftsFallbackIsTolerantAndTermCountIsBounded() {
        assertEquals(
            listOf("\"premier\" AND \"deuxieme\"", "\"premier\" OR \"deuxieme\""),
            SafeFts5Query.candidates("premier deuxieme troisieme", maximumTerms = 2)
        )
    }

    @Test
    fun ftsQueryRemovesFrenchIntentWordsBeforeMatching() {
        assertEquals(
            "\"réparer\" AND \"pompe\"",
            SafeFts5Query.fromUserText("Comment faire pour réparer une pompe")
        )
    }

    @Test
    fun ftsQueryEscapingTreatsOperatorsAsOrdinaryTerms() {
        assertEquals("\"OR\" AND \"NOT\" AND \"x\" AND \"1\"", SafeFts5Query.fromUserText("OR NOT x' 1"))
        assertEquals("", SafeFts5Query.fromUserText(" * : () "))
    }

    private fun lexiconDatabase(includeFts: Boolean = true): Connection {
        val connection = DriverManager.getConnection("jdbc:sqlite::memory:")
        connection.createStatement().use { statement ->
            statement.execute("""CREATE TABLE lexique (
                id INTEGER PRIMARY KEY AUTOINCREMENT, mot TEXT, phono TEXT, phono_ipa TEXT, lemme TEXT,
                cgram TEXT, genre TEXT, nombre TEXT, freq_mot REAL, freq_lemme REAL, is_lem INTEGER
            )""")
            statement.execute("""CREATE TABLE concepts (
                mot TEXT PRIMARY KEY, concreteness REAL, context_av REAL, valence REAL, arousal REAL,
                sensory_exp REAL, familiarity REAL, auditory REAL, visual REAL, associations TEXT
            )""")
            if (includeFts) {
                statement.execute("""CREATE VIRTUAL TABLE fts_concepts USING fts5(
                    mot, associations, tokenize='unicode61 remove_diacritics 2'
                )""")
            }
            statement.execute("""INSERT INTO lexique(mot,phono,phono_ipa,lemme,cgram,genre,nombre,freq_mot,freq_lemme,is_lem)
                VALUES ('abeille','abey','abɛj','abeille','NOM','f','s',12.5,12.5,1)""")
            statement.execute("""INSERT INTO lexique(mot,phono,phono_ipa,lemme,cgram,genre,nombre,freq_mot,freq_lemme,is_lem)
                VALUES ('sur','sur','syʁ','sur','PREP',NULL,NULL,50.0,50.0,1),
                       ('maximum','maksimom','maksimɔm','maximum','ADJ',NULL,NULL,10.0,10.0,1)""")
            statement.execute("""INSERT INTO concepts VALUES
                ('forêt',4.2,3.8,0.7,3.1,4.0,82.0,45.0,91.0,'bois|écosystème')""")
            if (includeFts) statement.execute("""INSERT INTO fts_concepts VALUES ('forêt','bois écosystème')""")
        }
        return connection
    }

    private fun romeDatabase(includeFts: Boolean = true): Connection {
        val connection = DriverManager.getConnection("jdbc:sqlite::memory:")
        connection.createStatement().use { statement ->
            statement.execute("""CREATE TABLE metiers (
                code_rome TEXT PRIMARY KEY, code_ogr INTEGER, libelle TEXT, definition TEXT, acces_metier TEXT,
                transition_eco TEXT, transition_num TEXT, transition_demo TEXT, emploi_reglemente TEXT,
                emploi_cadre TEXT, competences_json TEXT, contextes_json TEXT, secteurs_json TEXT, mobilites_json TEXT
            )""")
            statement.execute("""CREATE TABLE appellations (
                code_ogr INTEGER PRIMARY KEY, code_rome TEXT, libelle TEXT, libelle_court TEXT,
                transition_eco TEXT, transition_num TEXT, emploi_reglemente TEXT, emploi_cadre TEXT, peu_usite TEXT
            )""")
            statement.execute("""CREATE TABLE competences (
                code_ogr INTEGER PRIMARY KEY, libelle TEXT, categorie TEXT, sous_categorie TEXT, nature TEXT,
                definition TEXT, transition_eco TEXT, transition_num TEXT
            )""")
            statement.execute("""CREATE TABLE savoirs (
                code_ogr INTEGER PRIMARY KEY, libelle TEXT, categorie TEXT, sous_categorie TEXT, nature TEXT,
                transition_eco TEXT, transition_num TEXT
            )""")
            statement.execute("""CREATE TABLE contextes_travail (
                code_ogr INTEGER PRIMARY KEY, libelle TEXT, type_contexte TEXT
            )""")
            statement.execute("""CREATE TABLE arborescences (
                type_arbo TEXT, code TEXT, libelle TEXT, definition TEXT, contenu_json TEXT
            )""")
            if (includeFts) {
                statement.execute("""CREATE VIRTUAL TABLE fts_rome USING fts5(
                    type_entite, code_ref, titre, contenu, tokenize='unicode61 remove_diacritics 2'
                )""")
            }
            statement.execute("""INSERT INTO metiers VALUES (
                'M1805', 1805, 'Développeur / Développeuse informatique',
                'Conçoit et développe des applications.', 'Formation informatique',
                'Sobriété numérique', 'Outils numériques', 'Sans objet', 'non', 'oui',
                '{"competences":[{"code_ogr":42,"libelle":"Programmer une application"}],"savoirs":[{"code_ogr":7}],"ressources":[{"libelle":"Environnement de développement"}]}',
                '{"contextes":[{"code_ogr":1,"libelle":"Atelier informatique"}],"risques":[{"libelle":"Erreur de configuration pouvant exposer des données"}]}',
                '[{"libelle":"Numérique"}]', '[{"libelle":"Architecture logicielle"}]'
            )""")
            statement.execute("""INSERT INTO appellations VALUES
                (18051,'M1805','Développeur informatique','Développeur','non','oui','non','oui','non')""")
            statement.execute("""INSERT INTO competences VALUES
                (42,'Programmer une application','Développement','Programmation','Technique',
                 'Écrire et tester le code source.','non','oui')""")
            statement.execute("""INSERT INTO savoirs VALUES
                (7,'Algorithmique','Informatique','Algorithmique','Théorique','non','oui')""")
            statement.execute("""INSERT INTO contextes_travail VALUES (1,'Atelier informatique','lieu')""")
            statement.execute("""INSERT INTO arborescences VALUES
                ('competence','42','Programmation','Développement logiciel','{}')""")
            if (includeFts) statement.execute("""INSERT INTO fts_rome VALUES
                ('metier','M1805','Développeur informatique','Conçoit et développe des applications'),
                ('appellation','M1805','Développeur informatique','Développeur'),
                ('competence','42','Programmer une application','Écrire et tester le code source')""")
        }
        return connection
    }
}
