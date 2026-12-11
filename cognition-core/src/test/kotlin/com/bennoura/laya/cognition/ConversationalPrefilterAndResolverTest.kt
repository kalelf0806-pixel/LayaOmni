package com.bennoura.laya.cognition

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ConversationalPrefilterAndResolverTest {
    private val evaluatedAt = Instant.parse("2026-12-11T12:00:00Z")

    @Test
    fun prefilterRemovesIntentWordsButRetainsSpatialPrimitives() {
        val engine = ConversationalPrefilterEngine(SqliteLexiconRepository(SqliteReadOnlyDatabase(FixturePort())))
        val result = engine.analyze(
            "Comment puis-je faire pour placer la pompe au-dessus du réservoir ?",
            emptySet(),
            Instant.parse("2026-12-11T12:00:00Z")
        )
        assertFalse(result.lemmas.any { it in LexicalTokenPolicy.intentionWords })
        assertTrue(result.spatialAndQuantitativeConstraints.any { it.primitiveId == "ABOVE" })
    }

    @Test
    fun prefilterRejectsOversizedInputBeforeTokenization() {
        val engine = ConversationalPrefilterEngine(
            SqliteLexiconRepository(SqliteReadOnlyDatabase(FixturePort())),
            PrefilterConfig(maximumInputCharacters = 4)
        )
        assertFailsWith<IllegalArgumentException> {
            engine.analyze("agriculture", emptySet(), evaluatedAt)
        }
    }

    @Test
    fun prefilterPreservesAccentsForExactLexiqueAndPsycholinguisticLookups() {
        val engine = ConversationalPrefilterEngine(
            SqliteLexiconRepository(SqliteReadOnlyDatabase(FixturePort()))
        )
        val result = engine.analyze("électricité", emptySet(), evaluatedAt)
        assertEquals(listOf("électricité"), result.lemmas)
        assertEquals("électricité", result.profiles.single().word)
    }

    @Test
    fun phaticNoiseIsDiscardedAndKnownConceptIsMergedAsRevision() {
        val lexicon = SqliteLexiconRepository(SqliteReadOnlyDatabase(FixturePort()))
        val engine = ConversationalPrefilterEngine(lexicon)

        val noise = engine.analyze("Merci !", emptySet(), evaluatedAt)
        assertEquals(UtteranceKind.PHATIC_NOISE, noise.utteranceKind)
        assertEquals(MemoryGateDecision.DISCARD_NOISE, noise.gateDecision)

        val duplicate = engine.analyze("Agriculture", setOf("agriculture"), evaluatedAt)
        assertEquals(MemoryGateDecision.MERGE_REVISION, duplicate.gateDecision)
        assertTrue("agriculture" in duplicate.conceptKeys)
    }

    @Test
    fun prefilterRetainsSpatialPrimitiveAndClassifiesTransientInputs() {
        val engine = ConversationalPrefilterEngine(
            SqliteLexiconRepository(SqliteReadOnlyDatabase(FixturePort()))
        )
        val spatial = engine.analyze("sur agriculture", emptySet(), evaluatedAt)
        assertTrue(spatial.lemmas.contains("sur"))
        assertTrue(spatial.spatialAndQuantitativeConstraints.any { it.primitiveId == "ABOVE" })

        assertEquals(
            MemoryGateDecision.TRANSIENT_CONTEXT_ONLY,
            engine.analyze("Je suis inquiet", emptySet(), evaluatedAt).gateDecision
        )
        assertEquals(
            MemoryGateDecision.TRANSIENT_CONTEXT_ONLY,
            engine.analyze("Je pense que l'agriculture évoluera", emptySet(), evaluatedAt).gateDecision
        )
    }

    @Test
    fun resolverExpandsSemanticAssociationsAndStopsWhenGuidanceIsComplete() {
        val port = FixturePort()
        val lexicon = SqliteLexiconRepository(SqliteReadOnlyDatabase(port))
        val rome = SqliteRomeRepository(SqliteReadOnlyDatabase(port))
        val prefilter = ConversationalPrefilterEngine(lexicon)
        val resolver = IterativeKnowledgeResolver(lexicon, rome, prefilter, maxIterations = 5)

        val result = resolver.resolve("sur agriculture", emptySet(), evaluatedAt)

        assertEquals(2, result.iterationsExecuted)
        assertEquals(ResolutionStopReason.COMPLETENESS_REACHED, result.stopReason)
        assertTrue("irrigation" in result.discoveredTerms)
        assertTrue("pompe" in result.discoveredTerms)
        assertEquals("A1101", result.occupations.single().romeCode)
        assertTrue(result.plan.steps.isNotEmpty())
        assertTrue(result.plan.requiredToolsAndResources.contains("pompe d'irrigation"))
        assertTrue(result.plan.requiredKnowledge.contains("Hydraulique agricole"), "requiredKnowledge=${result.plan.requiredKnowledge}; conceptDefinitions=${result.occupations.single().concept.definitions}")
        assertTrue(result.plan.safetyRisksAndPrecautions.contains("Risque électrique en milieu humide"))
        assertTrue(result.plan.steps.any { it.preconditions.contains("Serre agricole") })
        assertTrue(result.plan.spatialAndQuantitativeConstraints.any { it.primitiveId == "ABOVE" })
        assertEquals(ExecutionReadinessStatus.GUIDANCE_ONLY_UNAPPROVED, result.plan.executionReadiness)
        result.occupations.flatMap { it.competencies }.forEach { competency ->
            assertEquals(CompetencyApprovalStatus.DRAFT, competency.approvalStatus)
            assertTrue(competency.validationTests.all { it.outcome == CompetencyTestOutcome.NOT_RUN })
        }
        assertTrue(result.plan.safetyRisksAndPrecautions.any { it.contains("validation humaine explicite") })
    }

    @Test
    fun resolverStopsAtConvergenceAndHonorsExplicitIterationBound() {
        val emptyPort = FixturePort(noSemanticAssociations = true, noRomeHits = true)
        val lexicon = SqliteLexiconRepository(SqliteReadOnlyDatabase(emptyPort))
        val rome = SqliteRomeRepository(SqliteReadOnlyDatabase(emptyPort))
        val resolver = IterativeKnowledgeResolver(lexicon, rome, ConversationalPrefilterEngine(lexicon), maxIterations = 5)

        val result = resolver.resolve("agriculture", emptySet(), evaluatedAt)
        assertEquals(1, result.iterationsExecuted)
        assertEquals(ResolutionStopReason.CONVERGED, result.stopReason)
        assertTrue(result.occupations.isEmpty())
        assertEquals(ExecutionReadinessStatus.GUIDANCE_ONLY_UNAPPROVED, result.plan.executionReadiness)
    }

    private class FixturePort(
        private val noSemanticAssociations: Boolean = false,
        private val noRomeHits: Boolean = false
    ) : SqliteReadOnlyQueryPort {
        private val schemas = mapOf(
            "lexique" to setOf("id", "mot", "phono", "phono_ipa", "lemme", "cgram", "genre", "nombre",
                "freq_mot", "freq_lemme", "is_lem"),
            "concepts" to setOf("mot", "concreteness", "context_av", "valence", "arousal", "sensory_exp",
                "familiarity", "auditory", "visual", "associations"),
            "fts_concepts" to setOf("mot", "associations"),
            "metiers" to setOf("code_rome", "libelle", "definition", "acces_metier", "transition_eco",
                "transition_num", "transition_demo", "emploi_reglemente", "emploi_cadre", "competences_json",
                "contextes_json", "secteurs_json", "mobilites_json"),
            "appellations" to setOf("code_ogr", "code_rome", "libelle", "libelle_court", "transition_eco",
                "transition_num", "emploi_reglemente", "emploi_cadre", "peu_usite"),
            "competences" to setOf("code_ogr", "libelle", "categorie", "sous_categorie", "nature", "definition",
                "transition_eco", "transition_num"),
            "savoirs" to setOf("code_ogr", "libelle", "categorie", "sous_categorie", "nature",
                "transition_eco", "transition_num"),
            "contextes_travail" to setOf("code_ogr", "libelle", "type_contexte"),
            "arborescences" to setOf("type_arbo", "code", "libelle", "definition", "contenu_json"),
            "fts_rome" to setOf("type_entite", "code_ref", "titre", "contenu")
        )

        override fun query(sql: String, parameters: List<Any?>): List<SqliteRow> {
            if (sql.startsWith("PRAGMA table_info")) {
                val table = Regex("table_info\\('([^']+)'\\)").find(sql)?.groupValues?.get(1)
                return schemas[table].orEmpty().sorted().map { row("name" to it) }
            }
            if (sql.contains("FROM lexique")) {
                val term = parameters.firstOrNull()?.toString().orEmpty()
                return if (term == "agriculture" || term == "sur" || term == "électricité") listOf(
                    row("id" to when (term) { "sur" -> 2L; "électricité" -> 3L; else -> 1L }, "mot" to term, "phono" to null,
                        "phono_ipa" to null, "lemme" to term, "cgram" to if (term == "sur") "PREP" else "NOM",
                        "genre" to null, "nombre" to null, "freq_mot" to 10.0, "freq_lemme" to 10.0, "is_lem" to 1L)
                ) else emptyList()
            }
            if (sql.contains("FROM concepts WHERE mot")) {
                val term = parameters.firstOrNull()?.toString().orEmpty()
                return if (term == "agriculture" || term == "électricité") listOf(profileRow(
                    if (noSemanticAssociations) "" else "irrigation|pompe d'irrigation", term
                )) else emptyList()
            }
            if (sql.contains("FROM fts_concepts")) {
                if (noSemanticAssociations || parameters.firstOrNull()?.toString()?.contains("agriculture") != true) {
                    return emptyList()
                }
                return listOf(profileRow("irrigation|pompe d'irrigation"))
            }
            if (sql.contains("FROM fts_rome")) {
                val query = parameters.firstOrNull()?.toString().orEmpty()
                return if (!noRomeHits && (query.contains("irrigation") || query.contains("pompe"))) listOf(
                    row("type_entite" to "metier", "code_ref" to "A1101",
                        "titre" to "Agriculteur", "contenu" to "irrigation pompe hydraulique")
                ) else emptyList()
            }
            if (sql.contains("FROM metiers")) return listOf(
                row("code_rome" to "A1101", "libelle" to "Agriculteur",
                    "definition" to "Conduire une exploitation agricole",
                    "acces_metier" to null, "transition_eco" to null, "transition_num" to null,
                    "transition_demo" to null, "emploi_reglemente" to null, "emploi_cadre" to null,
                    "competences_json" to """{"competences":[{"code_ogr":11,"libelle":"Utiliser une pompe","outils":["pompe d'irrigation"]}],"savoirs":[{"code_ogr":22,"libelle":"Hydraulique agricole"}]}""",
                    "contextes_json" to """{"risques":["Risque électrique en milieu humide"],"libelle":"Travail extérieur","contextes":[{"code_ogr":33}]}""",
                    "secteurs_json" to "[]", "mobilites_json" to "[]")
            )
            if (sql.contains("FROM appellations")) return emptyList()
            if (sql.contains("FROM competences")) return listOf(
                row("code_ogr" to 11L, "libelle" to "Utiliser une pompe", "categorie" to "Technique",
                    "sous_categorie" to "Irrigation", "nature" to "Savoir-faire",
                    "definition" to "Contrôler et utiliser la pompe d'irrigation",
                    "transition_eco" to null, "transition_num" to null)
            )
            if (sql.contains("FROM savoirs")) return listOf(row("code_ogr" to 22L, "libelle" to "Hydraulique agricole"))
            if (sql.contains("FROM contextes_travail")) return listOf(
                row("code_ogr" to 33L, "libelle" to "Serre agricole", "type_contexte" to "milieu humide")
            )
            return emptyList()
        }

        private fun profileRow(
            associations: String = "irrigation|pompe d'irrigation",
            word: String = "agriculture"
        ): SqliteRow = row(
            "mot" to word, "concreteness" to 4.2, "context_av" to 3.0, "valence" to 0.8,
            "arousal" to 2.0, "sensory_exp" to 3.5, "familiarity" to 75.0, "auditory" to 20.0,
            "visual" to 80.0, "associations" to associations
        )

        override fun close() = Unit
    }

    private companion object {
        fun row(vararg values: Pair<String, Any?>): SqliteRow = SqliteRow(linkedMapOf(*values))
    }
}
