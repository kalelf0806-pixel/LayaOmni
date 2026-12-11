package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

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
        val parsed = Json.parseToJsonElement(graph).jsonObject
        val reversed = JsonObject(
            parsed.toMutableMap().also { values ->
                values["@graph"] = JsonArray(parsed.getValue("@graph").jsonArray.reversed())
            }
        ).toString()
        val second = importer.importGraph(reversed, recordedAt)

        assertEquals(first.concepts, second.concepts)
        assertEquals(first.relations, second.relations)
        assertEquals(first.provenance, second.provenance)
        assertEquals(first.externalTargets, second.externalTargets)
        assertEquals(first.sourceId, second.sourceId)
    }

    @Test
    fun preservesMultipleSameLanguageLabelsInDedicatedProvenance() {
        val json = """
            [{"@id":"https://loterre.example/concept/a",
              "skos:prefLabel":[
                {"@language":"fr","@value":"Terme A"},
                {"@language":"fr","@value":"Terme A bis"},
                {"@language":"en","@value":"Term A"}
              ],
              "skos:altLabel":[{"@language":"fr","@value":"Synonyme A"}],
              "skos:hiddenLabel":{"fr":"Terme obsolète"}}]
        """.trimIndent()

        val result = importer.importGraph(json, recordedAt)
        val concept = result.concepts.single()
        val provenance = result.provenance.single()

        assertEquals(4, provenance.labels.count { it.language == "fr" })
        assertEquals(5, provenance.labels.size)
        assertTrue(provenance.labels.any { it.language == "fr" && it.value == "Terme A bis" })
        assertTrue(provenance.labels.any { it.kind == LoterreLiteralKind.ALTERNATIVE_LABEL && it.value == "Synonyme A" })
        assertTrue(provenance.labels.any { it.kind == LoterreLiteralKind.HIDDEN_LABEL && it.value == "Terme obsolète" })
        assertEquals("Term A", concept.labels["en"])
    }

    @Test
    fun importsRepresentativeRealLoterreExportAndCanonicalRoundTripsEveryProjection() {
        val json = requireNotNull(javaClass.getResourceAsStream("/loterre-real-excerpt.json"))
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        val realImporter = LoterreThesaurusImporter("http://data.loterre.fr/ark:/67375/P66")
        val first = realImporter.importGraph(json, recordedAt)
        val second = realImporter.importGraph(json, recordedAt)

        assertEquals(5, first.sourceNodeCount)
        assertEquals(1, first.ignoredNonConceptNodeCount)
        assertEquals(4, first.concepts.size)
        assertEquals(first.concepts, second.concepts)
        assertEquals(first.relations, second.relations)
        assertEquals(first.provenance, second.provenance)
        assertEquals(2, first.provenance.count { it.isDeprecated })
        assertEquals(4, first.relations.count { it.predicate == CognitiveRelationPredicate.BROADER_THAN })
        assertEquals(3, first.relations.count { it.predicate == CognitiveRelationPredicate.NARROWER_THAN })
        assertEquals(4, first.relations.count { it.predicate == CognitiveRelationPredicate.RELATED_TO })
        assertEquals(7, first.relations.count { it.predicate == CognitiveRelationPredicate.EQUIVALENT_TO })
        assertTrue(first.provenance.any { it.domain.any { entry -> entry.labels.isNotEmpty() } })
        assertTrue(first.provenance.any { it.semCategory.any { entry -> entry.labels.isNotEmpty() } })
        assertTrue(first.provenance.all { it.inScheme.isNotEmpty() && it.inScheme.all { entry -> entry.uri != null } })

        val conceptCodec = CanonicalCognitiveCodecs.forConcept()
        first.concepts.forEach { concept ->
            val encoded = conceptCodec.encode(concept)
            assertEquals(concept, conceptCodec.decode(encoded.json))
        }
        val relationCodec = CanonicalCognitiveCodecs.forRelation()
        first.relations.forEach { relation ->
            val encoded = relationCodec.encode(relation)
            assertEquals(relation, relationCodec.decode(encoded.json))
        }
    }


    @Test
    fun imports1511ConceptScaleGraphWith9716RelationsDeterministically() {
        val conceptCount = 1_511
        val expectedByPredicate = linkedMapOf(
            "broader" to 1_540,
            "narrower" to 1_540,
            "related" to 5_186,
            "exactMatch" to 1_450
        )
        val targets = Array(conceptCount) { linkedMapOf<String, MutableList<String>>() }
        expectedByPredicate.forEach { (predicate, edgeCount) ->
            repeat(edgeCount) { edgeIndex ->
                val from = edgeIndex % conceptCount
                val offset = edgeIndex / conceptCount + 1
                val to = (from + offset) % conceptCount
                targets[from].getOrPut(predicate) { mutableListOf() }
                    .add("https://scale.example/concept/$to")
            }
        }
        val graphJson = buildString {
            append("{\"noeuds\":[")
            repeat(conceptCount) { index ->
                if (index > 0) append(',')
                append("{\"@id\":\"https://scale.example/concept/$index\",")
                append("\"prefLabel\":{\"fr\":\"Concept $index\"}")
                targets[index].forEach { (predicate, uris) ->
                    append(",\"$predicate\":[")
                    append(uris.joinToString(",") { "\"$it\"" })
                    append(']')
                }
                append('}')
            }
            append("]}")
        }

        val startedAt = System.nanoTime()
        val first = importer.importGraph(graphJson, recordedAt)
        val second = importer.importGraph(graphJson, recordedAt)
        val elapsedNanos = System.nanoTime() - startedAt

        assertEquals(conceptCount, first.concepts.size)
        assertEquals(9_716, first.relations.size)
        assertEquals(expectedByPredicate.getValue("broader"), first.relations.count {
            it.predicate == CognitiveRelationPredicate.BROADER_THAN
        })
        assertEquals(expectedByPredicate.getValue("narrower"), first.relations.count {
            it.predicate == CognitiveRelationPredicate.NARROWER_THAN
        })
        assertEquals(expectedByPredicate.getValue("related"), first.relations.count {
            it.predicate == CognitiveRelationPredicate.RELATED_TO
        })
        assertEquals(expectedByPredicate.getValue("exactMatch"), first.relations.count {
            it.predicate == CognitiveRelationPredicate.EQUIVALENT_TO
        })
        assertEquals(first.concepts, second.concepts)
        assertEquals(first.relations, second.relations)
        assertTrue(elapsedNanos < 30_000_000_000L, "Scale import took longer than 30 seconds")
    }

    @Test
    fun ignoresDescriptiveRelationMetadataAndRetainsOnlyExplicitUriTargets() {
        val json = """
            {
              "total_noeuds": 2,
              "noeuds": [
                {
                  "uri":"https://loterre.example/concept/a",
                  "prefLabel":{"fr":"Terme A"},
                  "broader":{
                    "uri":"https://loterre.example/concept/b",
                    "prefLabel":{"fr":"Terme B"},
                    "source":"Wikidata"
                  },
                  "related":{
                    "prefLabel":{"fr":"Libellé descriptif sans cible"},
                    "source":"Wikidata"
                  },
                  "exactMatch":[
                    {"uri":"https://external.example/entity/a","prefLabel":{"fr":"Entité A"}},
                    {"prefLabel":{"fr":"Métadonnée sans URI"},"source":"Wikidata"}
                  ]
                },
                {
                  "uri":"https://loterre.example/concept/b",
                  "prefLabel":{"fr":"Terme B"}
                }
              ]
            }
        """.trimIndent()

        val result = importer.importGraph(json, recordedAt)

        assertEquals(2, result.concepts.size)
        assertEquals(2, result.relations.size)
        assertTrue(result.relations.any { it.predicate == CognitiveRelationPredicate.BROADER_THAN })
        assertTrue(result.relations.any { it.predicate == CognitiveRelationPredicate.EQUIVALENT_TO })
        assertEquals(
            setOf("https://external.example/entity/a"),
            result.externalTargets.values.toSet()
        )
    }

    @Test
    fun rejectsAnExplicitButMalformedRelationUriInsteadOfTreatingItAsMetadata() {
        val json = """
            [{
              "@id":"https://loterre.example/concept/a",
              "skos:prefLabel":{"fr":"Terme A"},
              "skos:related":{"@id":42,"prefLabel":{"fr":"Métadonnée"}}
            }]
        """.trimIndent()

        assertFailsWith<LoterreImportException> { importer.importGraph(json, recordedAt) }
    }

    @Test
    fun preservesDeprecatedFlagAndLoterreDomainMetadata() {
        val json = """
            [{
              "@id":"https://loterre.example/concept/obsolete",
              "skos:prefLabel":{"fr":"Ancien terme"},
              "deprecated":true,
              "domain":["Mémoire","Psychologie"],
              "semCategory":{"@id":"https://loterre.example/category/obsolete","prefLabel":{"fr":"Obsolète"}},
              "inScheme":{"@id":"https://loterre.example/scheme/memory","prefLabel":{"fr":"Thésaurus mémoire"}}
            }]
        """.trimIndent()

        val provenance = importer.importGraph(json, recordedAt).provenance.single()

        assertTrue(provenance.isDeprecated)
        assertEquals(
            listOf("Mémoire", "Psychologie"),
            provenance.domain.flatMap { it.labels }.map { it.value }
        )
        assertEquals("https://loterre.example/category/obsolete", provenance.semCategory.single().uri)
        assertEquals("Obsolète", provenance.semCategory.single().labels.single().value)
        assertEquals("https://loterre.example/scheme/memory", provenance.inScheme.single().uri)
        assertEquals("Thésaurus mémoire", provenance.inScheme.single().labels.single().value)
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
