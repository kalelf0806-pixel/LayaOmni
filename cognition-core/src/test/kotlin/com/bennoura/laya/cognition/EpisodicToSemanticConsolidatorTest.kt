package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class EpisodicToSemanticConsolidatorTest {
    private val occurred = Instant.parse("2026-12-10T08:00:00Z")
    private val recorded = Instant.parse("2026-12-11T10:00:00Z")

    private fun id(number: Int): CognitiveId =
        CognitiveId.parse("10000000-0000-0000-0000-${number.toString().padStart(12, '0')}")

    private fun observation(
        number: Int,
        group: String = "source-$number",
        statement: String = "Water boils at 100 °C at standard pressure",
        domain: String = "physics",
        scope: String? = "standard atmospheric pressure",
        conceptIds: List<CognitiveId> = emptyList()
    ): EpisodicConsolidationObservation {
        val episode = MemoryEpisode(
            id = id(number),
            kind = "controlled-observation",
            actorId = "observer-$number",
            context = "independent experimental context $number",
            objective = "observe boiling point",
            occurredAt = occurred,
            recordedAt = recorded
        )
        return EpisodicConsolidationObservation(
            episode = episode,
            statement = statement,
            domain = domain,
            independenceGroupId = group,
            conceptIds = conceptIds,
            scope = scope
        )
    }

    @Test
    fun requiresAtLeastTwoIndependentEpisodesAndAnExplicitThreshold() {
        assertFailsWith<IllegalArgumentException> {
            EpisodicToSemanticConsolidator.propose(
                listOf(observation(1), observation(2)),
                minimumIndependentEpisodes = 1,
                candidateStatus = EpistemicStatus.HYPOTHESIS,
                recordedAt = recorded
            )
        }
        val result = EpisodicToSemanticConsolidator.propose(
            listOf(observation(1), observation(2)),
            minimumIndependentEpisodes = 3,
            candidateStatus = EpistemicStatus.HYPOTHESIS,
            recordedAt = recorded
        )
        assertEquals(
            EpisodicConsolidationResult.InsufficientIndependentEpisodes(2, 3),
            result
        )
    }

    @Test
    fun repeatedEpisodesFromOneIndependenceGroupDoNotSatisfyThreshold() {
        val result = EpisodicToSemanticConsolidator.propose(
            listOf(observation(1, "same-lab"), observation(2, "same-lab"), observation(3, "same-lab")),
            minimumIndependentEpisodes = 2,
            candidateStatus = EpistemicStatus.INFERENCE,
            recordedAt = recorded
        )
        assertEquals(
            EpisodicConsolidationResult.InsufficientIndependentEpisodes(1, 2),
            result
        )
    }

    @Test
    fun createsUncorroboratedCandidateAndPreservesBothLinksToEveryEpisode() {
        val observations = listOf(observation(1), observation(2), observation(3))
        val before = observations.map { it.episode }
        val result = EpisodicToSemanticConsolidator.propose(
            observations,
            minimumIndependentEpisodes = 3,
            candidateStatus = EpistemicStatus.HYPOTHESIS,
            recordedAt = recorded
        )
        val candidate = assertIs<EpisodicConsolidationResult.Candidate>(result)

        assertEquals(EpistemicStatus.HYPOTHESIS, candidate.claim.status)
        assertTrue(candidate.claim.evidence.isEmpty())
        assertEquals(3, candidate.independentGroupCount)
        assertEquals(observations.map { it.episode.id }.sortedBy { it.value }, candidate.sourceEpisodeIds)
        assertEquals(6, candidate.relations.size)
        assertEquals(3, candidate.relations.count { it.predicate == CognitiveRelationPredicate.DERIVED_FROM })
        assertEquals(3, candidate.relations.count { it.predicate == CognitiveRelationPredicate.OBSERVED_IN })
        assertEquals(candidate.sourceEpisodeIds.toSet(), candidate.relations.map { it.toId }.toSet())
        assertTrue(candidate.relations.all { it.fromId == candidate.claim.id })
        assertTrue(candidate.relations.all { it.provenance.sourceId == it.toId })
        assertEquals(before, observations.map { it.episode })
    }

    @Test
    fun resultIsDeterministicRegardlessOfObservationOrder() {
        val observations = listOf(observation(1), observation(2), observation(3))
        val first = EpisodicToSemanticConsolidator.propose(
            observations, 3, EpistemicStatus.INFERENCE, recorded
        )
        val second = EpisodicToSemanticConsolidator.propose(
            observations.reversed(), 3, EpistemicStatus.INFERENCE, recorded
        )
        assertEquals(first, second)
    }

    @Test
    fun rejectsIncoherentPropositionsRatherThanCombiningUnrelatedEpisodes() {
        val result = EpisodicToSemanticConsolidator.propose(
            listOf(observation(1), observation(2, statement = "Water freezes at 0 °C")),
            minimumIndependentEpisodes = 2,
            candidateStatus = EpistemicStatus.HYPOTHESIS,
            recordedAt = recorded
        )
        assertIs<EpisodicConsolidationResult.IncoherentEpisodes>(result)
    }

    @Test
    fun normalizesWhitespaceAndCaseButPreservesTheOriginalEpisodeRecords() {
        val observations = listOf(
            observation(1, statement = "Water boils at 100 °C"),
            observation(2, statement = "  WATER   BOILS AT 100 °C ")
        )
        val result = EpisodicToSemanticConsolidator.propose(
            observations, 2, EpistemicStatus.HYPOTHESIS, recorded
        )
        assertIs<EpisodicConsolidationResult.Candidate>(result)
    }

    @Test
    fun cannotCreateCorroboratedClaimFromEpisodesAlone() {
        assertFailsWith<IllegalArgumentException> {
            EpisodicToSemanticConsolidator.propose(
                listOf(observation(1), observation(2)),
                2,
                EpistemicStatus.CORROBORATED,
                recorded
            )
        }
    }

    @Test
    fun rejectsDuplicateEpisodeIdsAndKeepsConceptScopeCoherence() {
        assertFailsWith<IllegalArgumentException> {
            EpisodicToSemanticConsolidator.propose(
                listOf(observation(1), observation(1, group = "another-source")),
                2,
                EpistemicStatus.HYPOTHESIS,
                recorded
            )
        }
        val incoherent = EpisodicToSemanticConsolidator.propose(
            listOf(
                observation(1, conceptIds = listOf(id(100))),
                observation(2, conceptIds = listOf(id(101)))
            ),
            2,
            EpistemicStatus.HYPOTHESIS,
            recorded
        )
        assertIs<EpisodicConsolidationResult.IncoherentEpisodes>(incoherent)
    }
}
