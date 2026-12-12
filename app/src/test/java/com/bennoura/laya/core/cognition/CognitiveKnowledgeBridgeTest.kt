package com.bennoura.laya.core.cognition

import com.bennoura.laya.cognition.CompetencyApprovalStatus
import com.bennoura.laya.cognition.CompetencyTestOutcome
import com.bennoura.laya.cognition.SqliteReadOnlyDatabase
import com.bennoura.laya.cognition.JdbcSqliteReadOnlyQueryPort
import com.bennoura.laya.skills.core.SkillResult
import com.bennoura.laya.skills.nativeimpl.RomeGuidanceNativeSkill
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class CognitiveKnowledgeBridgeTest {
    @Test
    fun bridgeRetriesMissingDatabasesAndRomeSkillKeepsEveryCompetencyDraftAndNotRun() = runBlocking {
        Class.forName("org.sqlite.JDBC")
        val directory = Files.createTempDirectory("cognitive-knowledge-bridge").toFile()
        val lexiconFile = File(directory, CognitiveKnowledgeBridge.LEXICON_FILE)
        val romeFile = File(directory, CognitiveKnowledgeBridge.ROME_FILE)
        createLexiconDatabase(lexiconFile)

        val bridge = CognitiveKnowledgeBridge(
            storageReady = { true },
            directory = { directory },
            databaseOpener = { file -> SqliteReadOnlyDatabase.openReadOnly(file.toPath()) }
        )
        try {
            assertFalse(bridge.refresh(), "ROME absent: bridge must remain unavailable without throwing")
            assertTrue(bridge.lastLoadError?.contains(CognitiveKnowledgeBridge.ROME_FILE) == true)
            assertNotNull(bridge.lexiconRepository())
            assertNull(bridge.knowledgeResolver())

            createRomeDatabase(romeFile)
            assertTrue(bridge.ensureLoaded(), "bridge must retry when the missing ROME file is copied")
            assertNull(bridge.lastLoadError)
            val resolver = assertNotNull(bridge.knowledgeResolver())
            val resolved = resolver.resolve("développeur informatique", emptySet(), java.time.Instant.parse("2026-12-11T12:00:00Z"))
            assertTrue(resolved.occupations.isNotEmpty())
            val competencies = resolved.occupations.flatMap { it.competencies }
            assertTrue(competencies.isNotEmpty())
            assertTrue(competencies.all { it.approvalStatus == CompetencyApprovalStatus.DRAFT })
            assertTrue(competencies.flatMap { it.validationTests }.isNotEmpty())
            assertTrue(competencies.flatMap { it.validationTests }.all { it.outcome == CompetencyTestOutcome.NOT_RUN })

            val skillResult = RomeGuidanceNativeSkill(bridge).executeQuery("développeur informatique")
            assertTrue(skillResult is SkillResult.Markdown)
            val markdown = skillResult.content
            assertTrue(markdown.contains("GUIDANCE_ONLY_UNAPPROVED"))
            assertTrue(markdown.contains("DRAFT"))
            assertTrue(markdown.contains("NOT_RUN"))
            assertTrue(markdown.contains("aucune exécution physique autorisée", ignoreCase = true))
        } finally {
            bridge.close()
            lexiconFile.delete()
            romeFile.delete()
            directory.deleteRecursively()
        }
    }

    @Test
    fun bridgeReturnsUnavailableWhenBothDatabasesAreAbsent() {
        val directory = Files.createTempDirectory("cognitive-knowledge-empty").toFile()
        val bridge = CognitiveKnowledgeBridge(
            storageReady = { true },
            directory = { directory },
            databaseOpener = { file -> SqliteReadOnlyDatabase.openReadOnly(file.toPath()) }
        )
        try {
            assertFalse(bridge.ensureLoaded())
            assertTrue(bridge.lastLoadError?.contains(CognitiveKnowledgeBridge.ROME_FILE) == true)
            val unavailable = runBlocking {
                RomeGuidanceNativeSkill(bridge).executeQuery("développeur informatique")
            }
            assertTrue(unavailable is SkillResult.Markdown)
            assertTrue(unavailable.content.contains(CognitiveKnowledgeBridge.ROME_FILE))
            assertNull(bridge.prefilterEngine())
            assertNull(bridge.knowledgeResolver())
        } finally {
            bridge.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun cognitionReferenceUsesReadOnlyFtsBm25AndDegradesWhenDatabaseIsAbsent() {
        Class.forName("org.sqlite.JDBC")
        val directory = Files.createTempDirectory("cognition-reference").toFile()
        val referenceFile = File(directory, CognitiveKnowledgeBridge.COGNITION_REFERENCE_FILE)
        val bridge = CognitiveKnowledgeBridge(
            storageReady = { true },
            directory = { directory },
            databaseOpener = { file -> SqliteReadOnlyDatabase.openReadOnly(file.toPath()) },
            referenceDatabaseOpener = { file ->
                JdbcSqliteReadOnlyQueryPort(
                    DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath),
                    closeConnection = true
                )
            }
        )
        try {
            assertTrue(bridge.searchCognitionReference("SOAR memory").isEmpty())
            assertNull(bridge.lastLoadError, "an optional missing database must not become a bridge load error")

            DriverManager.getConnection("jdbc:sqlite:" + referenceFile.absolutePath).use { connection ->
                connection.createStatement().use { statement ->
                    statement.execute("CREATE VIRTUAL TABLE fts_cognition USING fts5(type_entite, titre, contenu)")
                    statement.execute(
                        "INSERT INTO fts_cognition(type_entite,titre,contenu) VALUES " +
                            "('concept','SOAR architecture','SOAR memory architecture; SOAR memory working memory; cognitive architecture')," +
                            "('ouvrage','Memory overview','SOAR memory overview')"
                    )
                }
            }

            val hits = bridge.searchCognitionReference("SOAR memory", limit = 5)
            assertEquals(2, hits.size)
            assertEquals("SOAR architecture", hits.first().titre, "BM25 must rank the more relevant reference first")
            assertEquals("concept", hits.first().typeEntite)
            assertTrue(hits.first().contenu.contains("working memory"))
            assertTrue(bridge.searchCognitionReference("SOAR memory nonexistent", limit = 5).isNotEmpty(),
                "the OR candidate must recover partial matches when the strict AND candidate is empty")
            assertTrue(bridge.searchCognitionReference("SOAR OR *", limit = 5).isNotEmpty(),
                "FTS operators supplied by the user must be treated as literal-safe terms")
        } finally {
            bridge.close()
            referenceFile.delete()
            directory.deleteRecursively()
        }
    }

    @Test
    fun cognitionReferenceFallsBackToRelationalSqlWhenFts5IsUnavailable() {
        Class.forName("org.sqlite.JDBC")
        val directory = Files.createTempDirectory("cognition-reference-no-fts").toFile()
        val referenceFile = File(directory, CognitiveKnowledgeBridge.COGNITION_REFERENCE_FILE)
        DriverManager.getConnection("jdbc:sqlite:" + referenceFile.absolutePath).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("""CREATE TABLE concepts_cogmemo (
                    label_fr TEXT, label_en TEXT, synonymes TEXT, def_fr TEXT, def_en TEXT
                )""")
                statement.execute("""CREATE TABLE ouvrages_reference (
                    source TEXT, section TEXT, content TEXT
                )""")
                statement.execute("""INSERT INTO concepts_cogmemo VALUES
                    ('Mémoire de travail', 'Working memory', 'mémoire cognitive',
                     'Stockage temporaire de l information', 'Temporary information storage')""")
                statement.execute("""INSERT INTO ouvrages_reference VALUES
                    ('Traité de cognition', 'Mémoire', 'La mémoire organise les connaissances et les rappels')""")
            }
        }

        val bridge = CognitiveKnowledgeBridge(
            storageReady = { true },
            directory = { directory },
            databaseOpener = { file -> SqliteReadOnlyDatabase.openReadOnly(file.toPath()) },
            referenceDatabaseOpener = { file ->
                JdbcSqliteReadOnlyQueryPort(
                    DriverManager.getConnection("jdbc:sqlite:" + file.absolutePath),
                    closeConnection = true
                )
            }
        )
        try {
            val hits = bridge.searchCognitionReference("mémoire", limit = 5)
            assertEquals(2, hits.size)
            assertTrue(hits.any { it.typeEntite == "CONCEPT_COGMEMO" && it.titre.contains("Working memory") })
            assertTrue(hits.any { it.typeEntite == "OUVRAGE_REFERENCE" && it.titre.contains("Traité de cognition") })
        } finally {
            bridge.close()
            referenceFile.delete()
            directory.deleteRecursively()
        }
    }

    private fun createLexiconDatabase(file: File) {
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("""CREATE TABLE lexique (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, mot TEXT, phono TEXT, phono_ipa TEXT, lemme TEXT,
                    cgram TEXT, genre TEXT, nombre TEXT, freq_mot REAL, freq_lemme REAL, is_lem INTEGER
                )""")
                statement.execute("""CREATE TABLE concepts (
                    mot TEXT PRIMARY KEY, concreteness REAL, context_av REAL, valence REAL, arousal REAL,
                    sensory_exp REAL, familiarity REAL, auditory REAL, visual REAL, associations TEXT
                )""")
                statement.execute("""CREATE VIRTUAL TABLE fts_concepts USING fts5(
                    mot, associations, tokenize='unicode61 remove_diacritics 2'
                )""")
                statement.execute("""INSERT INTO lexique(mot,phono,phono_ipa,lemme,cgram,genre,nombre,freq_mot,freq_lemme,is_lem)
                    VALUES ('développeur','developpeur','developpœʁ','développeur','NOM','m','s',4.0,4.0,1),
                           ('informatique','informatik','ɛ̃fɔʁmatik','informatique','NOM','f','s',5.0,5.0,1)""")
                statement.execute("""INSERT INTO concepts VALUES
                    ('développeur',3.8,3.5,0.2,2.0,3.0,70.0,20.0,60.0,'programmation|logiciel')""")
                statement.execute("""INSERT INTO fts_concepts VALUES
                    ('développeur','programmation logiciel')""")
            }
        }
    }

    private fun createRomeDatabase(file: File) {
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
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
                statement.execute("""CREATE VIRTUAL TABLE fts_rome USING fts5(
                    type_entite, code_ref, titre, contenu, tokenize='unicode61 remove_diacritics 2'
                )""")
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
                statement.execute("""INSERT INTO fts_rome VALUES
                    ('metier','M1805','Développeur informatique','Conçoit et développe des applications'),
                    ('appellation','M1805','Développeur informatique','Développeur'),
                    ('competence','42','Programmer une application','Écrire et tester le code source')""")
            }
        }
    }
}
