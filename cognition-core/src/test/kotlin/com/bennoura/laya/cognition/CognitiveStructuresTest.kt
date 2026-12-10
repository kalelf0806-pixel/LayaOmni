package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CognitiveStructuresTest {
    private val sourceId = CognitiveId.generate()
    private val evidenceId = CognitiveId.generate()
    private val premiseId = CognitiveId.generate()
    private val conclusionId = CognitiveId.generate()

    @Test
    fun inferenceRequiresPremisesAndResult() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveInference(
                conclusionClaimId = conclusionId,
                premiseClaimIds = emptyList(),
                premiseEvidenceIds = emptyList(),
                method = InferenceMethod.DEDUCTION,
                resultSummary = "Result"
            )
        }
        assertFailsWith<IllegalArgumentException> {
            CognitiveInference(
                conclusionClaimId = conclusionId,
                premiseClaimIds = listOf(premiseId),
                premiseEvidenceIds = emptyList(),
                method = InferenceMethod.DEDUCTION,
                resultSummary = " "
            )
        }
    }

    @Test
    fun statisticalInferenceMustIdentifyItsModel() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveInference(
                conclusionClaimId = conclusionId,
                premiseClaimIds = listOf(premiseId),
                premiseEvidenceIds = emptyList(),
                method = InferenceMethod.STATISTICAL_MODEL,
                resultSummary = "Estimated result"
            )
        }
    }

    @Test
    fun inferenceRejectsSelfReferenceAndInvalidUncertainty() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveInference(
                conclusionClaimId = conclusionId,
                premiseClaimIds = listOf(conclusionId),
                premiseEvidenceIds = emptyList(),
                method = InferenceMethod.DEDUCTION,
                resultSummary = "Result"
            )
        }
        assertFailsWith<IllegalArgumentException> {
            CognitiveInference(
                conclusionClaimId = conclusionId,
                premiseClaimIds = listOf(premiseId),
                premiseEvidenceIds = emptyList(),
                method = InferenceMethod.DEDUCTION,
                resultSummary = "Result",
                uncertainty = -0.1
            )
        }
    }

    @Test
    fun episodeKeepsEventAndAcquisitionTimesSeparate() {
        val occurred = Instant.parse("2026-03-01T10:00:00Z")
        val acquired = Instant.parse("2026-03-01T10:05:00Z")
        val episode = MemoryEpisode(
            kind = "instrument_observation",
            occurredAt = occurred,
            acquiredAt = acquired,
            evidenceIds = listOf(evidenceId),
            actions = listOf(EpisodeAction("Read sensor", "Reading recorded")),
            consequences = listOf(EpisodeConsequence("Observation available", evidenceId))
        )

        assertEquals(occurred, episode.occurredAt)
        assertEquals(acquired, episode.acquiredAt)
        assertEquals(evidenceId, episode.consequences.single().evidenceId)
    }

    @Test
    fun episodeRejectsDuplicateEvidenceAndBlankActions() {
        assertFailsWith<IllegalArgumentException> {
            MemoryEpisode(
                kind = "test",
                occurredAt = Instant.EPOCH,
                evidenceIds = listOf(evidenceId, evidenceId)
            )
        }
        assertFailsWith<IllegalArgumentException> {
            EpisodeAction(" ")
        }
    }

    @Test
    fun conceptRequiresLabelsAndPreservesExternalUris() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveConcept(labels = emptyMap())
        }
        val concept = CognitiveConcept(
            labels = mapOf("fr" to "Eau", "en" to "Water"),
            definitions = mapOf("fr" to "Substance composée notamment de H₂O."),
            externalUris = mapOf("wikidata" to "https://www.wikidata.org/entity/Q283")
        )

        assertEquals("Water", concept.labels["en"])
        assertEquals("https://www.wikidata.org/entity/Q283", concept.externalUris["wikidata"])
    }

    @Test
    fun relationRequiresDistinctEndpointsAndProvenance() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveRelation(
                fromId = premiseId,
                toId = premiseId,
                predicate = CognitiveRelationPredicate.RELATED_TO,
                provenance = RelationProvenance(sourceId)
            )
        }
        val relation = CognitiveRelation(
            fromId = premiseId,
            toId = conclusionId,
            predicate = CognitiveRelationPredicate.DERIVED_FROM,
            provenance = RelationProvenance(sourceId, evidenceId, "Supported by source excerpt")
        )
        assertEquals(CognitiveRelationPredicate.DERIVED_FROM, relation.predicate)
        assertEquals(evidenceId, relation.provenance.evidenceId)
    }
}
