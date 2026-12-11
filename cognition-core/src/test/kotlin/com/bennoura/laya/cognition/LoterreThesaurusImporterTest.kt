package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LoterreThesaurusImporterTest {
    private val recordedAt = Instant.parse("2026-12-11T10:00:00Z")
    private val importer = LoterreThesaurusImporter("https://loterre.example/thesaurus")

    private val graph = """
        {
          "@graph": [
            {
              "@id": "https://loterre.example/concept/water",
              "skos:prefLabel": {"fr":"Eau","en":"Water"},
              "skos:definition": [
                {"@language":"fr","@value":"Substance liquide."},
                {"@language":"en","@value":"A liquid substance."}
              ],
              "skos:broader": [
                {"@id":"https://loterre.example/concept/fluid"},
                {"@id":"https://loterre.example/concept/matter"}
              ],
              "skos:related": {"@id":"https://loterre.example/concept/hydrology"},
              "skos:exactMatch": {"@id":"https://external.example/entity/water"}
            },
            {
              "@id": "https://loterre.example/concept/fluid",
              "skos:prefLabel": [
                {"@language":"fr","@value":"Fluide"},
                {"@language":"en","@value":"Fluid"}
              ],
              "skos:narrower": {"@id":"https://loterre.example/concept/water"}
            },
            {
              "@id": "https://loterre.example/concept/matter",
              "skos:prefLabel": {"fr":"Matière"}
            },
            {
              "@id": "https://loterre.example/concept/hydrology",
              "skos:prefLabel": {"fr":"Hydrologie"}
            }
          ]
        }
    """.trimIndent()

    @Test
    fun importsMultilingualLabelsDefinitionsAndVariableTypedRelationCardinalities() {
        val result = importer.importGraph(graph, recordedAt)
        val water = result.concepts.single { it.externalUris["loterre"] == "https://loterre.example/concept/water" }
        val waterProvenance = result.provenance.single { it.conceptId == water.id }

        assertEquals("Eau", water.labels["fr"])
        assertEquals("Water", water.labels["en"])
        assertEquals("Substance liquide.", water.definitions["fr"])
        assertEquals("A liquid substance.", water.definitions["en"])
        assertEquals("https://loterre.example/concept/water", water.externalUris["loterre"])
        assertEquals(2, waterProvenance.labels.size)
        assertEquals(2, waterProvenance.definitions.size)
        assertEquals("https://loterre.example/thesaurus", waterProvenance.sourceUri)

        assertEquals(2, result.relations.count { it.predicate == CognitiveRelationPredicate.BROADER_THAN })
        assertEquals(1, result.relations.count { it.predicate == CognitiveRelationPredicate.NARROWER_THAN })
        assertEquals(1, result.relations.count { it.predicate == CognitiveRelationPredicate.RELATED_TO })
        assertEquals(1, result.relations.count { it.predicate == CognitiveRelationPredicate.EQUIVALENT_TO })
        assertEquals(5, result.relations.size)
        assertTrue(result.relations.all { it.provenance.sourceId == result.sourceId })
        assertTrue(result.relations.all { it.provenance.recordedAt == recordedAt })
        assertEquals(1, result.externalTargets.size)
        assertEquals(
            "https://external.example/entity/water",
            result.externalTargets.values.single()
        )
    }

    @Test
    fun importIsDeterministicAcrossNodeAndRelationInputOrdering() {
        val first = importer.importGraph(graph, recordedAt)
        val reversed = graph
            .replace(
                "\"https://loterre.example/concept/fluid\"},\n                {\"@id\":\"https://loterre.example/concept/matter\"}",
                "\"https://loterre.example/concept/matter\"},\n                {\"@id\":\"https://loterre.example/concept/fluid\"}"
            )
            .let { source ->
                val root = kotlinx.serialization.json.Json.parseToJsonElement(source).jsonObject
                val nodes = root.getValue("@graph").jsonArray.reversed()
                kotlinx.serialization.json.Json.encodeToString(
                    kotlinx.serialization.json.JsonElement.serializer(),
                    kotlinx.serialization.json.buildJsonObject { put("@graph", kotlinx.serialization.json.JsonArray(nodes)) }
                )
            }
        val second = importer.importGraph(reversed, recordedAt)

        assertEquals(first.concepts, second.concepts)
        assertEquals(first.relations, second.relations)
        assertEquals(first.provenance, second.provenance)
        assertEquals(first.externalTargets, second.externalTargets)
        assertEquals(first.sourceId, second.sourceId)
        assertNotEquals(CognitiveId.generate(), first.sourceId)
    }

    @Test
    fun preservesMultipleSameLanguageLabelsInDedicatedProvenance() {
        val json = """
            [{"@id":"https://loterre.example/concept/a",
              "skos:prefLabel":[
                {"@language":"fr","@value":"Terme A"},
                {"@language":"fr","@value":"Terme A bis"},
                {"@language":"en","@value":"Term A"}
              ]}]
        """.trimIndent()

        val result = importer.importGraph(json, recordedAt)
        val concept = result.concepts.single()
        val provenance = result.provenance.single()

        assertEquals(2, provenance.labels.count { it.language == "fr" })
        assertEquals(3, provenance.labels.size)
        assertTrue(concept.labels["fr"] in setOf("Terme A", "Terme A bis"))
        assertEquals("Term A", concept.labels["en"])
    }

    @Test
    fun rejectsMissingInvalidOrNonAbsoluteCanonicalUris() {
        val missing = """[{"skos:prefLabel":{"fr":"Sans URI"}}]"""
        val invalid = """[{"@id":"not a uri","skos:prefLabel":{"fr":"Terme"}}]"""
        val relative = """[{"@id":"/relative","skos:prefLabel":{"fr":"Terme"}}]"""

        assertFailsWith<LoterreImportException> { importer.importGraph(missing, recordedAt) }
        assertFailsWith<LoterreImportException> { importer.importGraph(invalid, recordedAt) }
        assertFailsWith<LoterreImportException> { importer.importGraph(relative, recordedAt) }
    }

    @Test
    fun rejectsConceptWithoutAnyLabelAndMalformedJson() {
        val noLabel = """[{"@id":"https://loterre.example/concept/no-label"}]"""
        assertFailsWith<LoterreImportException> { importer.importGraph(noLabel, recordedAt) }
        assertFailsWith<LoterreImportException> { importer.importGraph("{broken", recordedAt) }
    }

    @Test
    fun rejectsSelfRelationsInsteadOfCreatingInvalidGraphEdges() {
        val self = """
            [{
              "@id":"https://loterre.example/concept/self",
              "skos:prefLabel":{"fr":"Auto-référence"},
              "skos:related":{"@id":"https://loterre.example/concept/self"}
            }]
        """.trimIndent()

        assertFailsWith<LoterreImportException> { importer.importGraph(self, recordedAt) }
    }

    @Test
    fun retainsExternalRelationTargetsExplicitlyWithoutInventingConceptNodes() {
        val json = """
            [{
              "@id":"https://loterre.example/concept/a",
              "skos:prefLabel":{"fr":"Terme A"},
              "skos:exactMatch":[
                {"@id":"https://external.example/concept/a"},
                {"@id":"https://external.example/concept/a2"}
              ]
            }]
        """.trimIndent()

        val result = importer.importGraph(json, recordedAt)

        assertEquals(1, result.concepts.size)
        assertEquals(2, result.relations.size)
        assertEquals(2, result.externalTargets.size)
        assertTrue(result.relations.all { it.predicate == CognitiveRelationPredicate.EQUIVALENT_TO })
        assertTrue(result.relations.all { it.toId in result.externalTargets.keys })
    }

    @Test
    fun doesNotCreatePersonalEpisodesOrClaimsAndUsesDedicatedTerminologyProvenance() {
        val result = importer.importGraph(graph, recordedAt)

        assertEquals(result.concepts.map { it.id }.toSet(), result.provenance.map { it.conceptId }.toSet())
        assertTrue(result.provenance.all { it.sourceUri == "https://loterre.example/thesaurus" })
        assertTrue(result.concepts.none { it.labels.isEmpty() })
    }
}
