package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class CognitiveKnowledgeRankerTest {
    private val now = Instant.parse("2026-12-11T00:00:00Z")
    private val recorded = Instant.parse("2026-12-10T00:00:00Z")

    private fun claim(
        statement: String,
        status: EpistemicStatus = EpistemicStatus.HYPOTHESIS,
        links: List<ClaimEvidenceLink> = emptyList(),
        revision: Int = 1,
        recordedAt: Instant = recorded
    ) = CognitiveClaim(
        statement = statement,
        domain = "environment",
        status = status,
        evidence = links,
        revision = revision,
        recordedAt = recordedAt
    )

    private fun source(path: String) = CognitiveSource(
        kind = CognitiveSourceKind.PUBLICATION,
        locator = "https://example.test/" + path
    )

    private fun evidence(
        source: CognitiveSource,
        kind: EvidenceKind = EvidenceKind.EXCERPT,
        measuredValue: Double? = null,
        unit: String? = null,
        uncertainty: Double? = null
    ) = CognitiveEvidence(
        sourceId = source.id,
        kind = kind,
        locator = "section-1",
        content = if (measuredValue == null) "Evidence text" else null,
        measuredValue = measuredValue,
        unit = unit,
        uncertainty = uncertainty
    )

    private fun authority(
        source: CognitiveSource,
        role: SourceAuthorityRole = SourceAuthorityRole.SECONDARY
    ) = SourceAuthorityAssessment(
        sourceId = source.id,
        domain = "environment",
        role = role,
        independenceGroupId = "group-" + source.id.value,
        rationale = "Synthetic domain-specific assessment.",
        assessedAt = now,
        assessmentMethod = "synthetic-test"
    )

    private fun rank(
        claims: List<CognitiveClaim>,
        evidence: List<CognitiveEvidence>,
        sources: List<CognitiveSource>,
        authorities: List<SourceAuthorityAssessment>,
        freshness: Map<CognitiveId, InformationFreshness> = emptyMap()
    ): CognitiveKnowledgeRankingReport {
        val freshnessMap = freshness.mapValues { (id, status) ->
            FreshnessAssessment(id, status, now, now, "Synthetic assessment.")
        }
        val comparison = CognitiveClaimComparator.compare(
            comparisonKey = "same-proposition",
            candidates = claims.mapIndexed { index, item ->
                ClaimComparisonCandidate(
                    item,
                    if (index == 0) ClaimPosition.AFFIRMS else ClaimPosition.DENIES
                )
            },
            evidenceById = evidence.associateBy { it.id },
            sourcesById = sources.associateBy { it.id },
            authorityAssessments = authorities,
            freshnessByClaimId = freshnessMap,
            assessedAt = now
        )
        return CognitiveKnowledgeRanker.rank(
            comparison, claims, evidence.associateBy { it.id }
        )
    }

    private fun dimension(
        pair: PairwiseKnowledgeRanking,
        dimension: KnowledgeRankingDimension
    ) = pair.dimensions.single { it.dimension == dimension }

    private fun current(claims: List<CognitiveClaim>) =
        claims.associate { it.id to InformationFreshness.VERIFIED_CURRENT_AS_OF }

    @Test
    fun clearStructuralAdvantageProducesDominanceWithoutScore() {
        val a = source("a")
        val b = source("b")
        val c = source("c")
        val ea = evidence(a)
        val eb = evidence(b)
        val ec = evidence(c)
        val first = claim(
            "First",
            EpistemicStatus.HYPOTHESIS,
            listOf(
                ClaimEvidenceLink(ea.id, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(eb.id, EvidenceRelation.SUPPORTS)
            )
        )
        val second = claim(
            "Second",
            EpistemicStatus.HYPOTHESIS,
            listOf(ClaimEvidenceLink(ec.id, EvidenceRelation.SUPPORTS))
        )
        val result = rank(
            listOf(first, second), listOf(ea, eb, ec), listOf(a, b, c),
            listOf(authority(a), authority(b), authority(c)),
            mapOf(
                first.id to InformationFreshness.VERIFIED_CURRENT_AS_OF,
                second.id to InformationFreshness.SUPERSEDED
            )
        )
        val pair = result.pairwiseComparisons.single()
        assertEquals(PairwiseKnowledgeRankingOutcome.FIRST_DOMINATES, pair.outcome)
        assertEquals(listOf(first.id), result.nonDominatedClaimIds)
        assertEquals(
            RankingDimensionRelation.FIRST_PREFERRED,
            dimension(pair, KnowledgeRankingDimension.INDEPENDENT_SUPPORTING_GROUPS).relation
        )
        assertEquals(
            RankingDimensionRelation.FIRST_PREFERRED,
            dimension(pair, KnowledgeRankingDimension.FRESHNESS).relation
        )
        assertTrue(result.notes.any { it.contains("not a probability") })
    }

    @Test
    fun tradeOffsAreNotCollapsedIntoOneWinner() {
        val a = source("a")
        val b = source("b")
        val c = source("c")
        val ea = evidence(a)
        val eb = evidence(b)
        val ec = evidence(c)
        val first = claim(
            "First",
            links = listOf(
                ClaimEvidenceLink(ea.id, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(eb.id, EvidenceRelation.SUPPORTS)
            )
        )
        val second = claim(
            "Second",
            links = listOf(ClaimEvidenceLink(ea.id, EvidenceRelation.SUPPORTS))
        )
        val result = rank(
            listOf(first, second), listOf(ea, eb, ec), listOf(a, b, c),
            listOf(authority(a), authority(b), authority(c)),
            mapOf(
                first.id to InformationFreshness.SUPERSEDED,
                second.id to InformationFreshness.VERIFIED_CURRENT_AS_OF
            )
        )
        assertEquals(PairwiseKnowledgeRankingOutcome.TRADE_OFF, result.pairwiseComparisons.single().outcome)
        assertEquals(setOf(first.id, second.id), result.nonDominatedClaimIds.toSet())
    }

    @Test
    fun incompleteEvidencePreventsDominanceAndRemainsVisible() {
        val a = source("a")
        val ea = evidence(a)
        val missingId = CognitiveId.generate()
        val first = claim(
            "Incomplete",
            links = listOf(
                ClaimEvidenceLink(ea.id, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(missingId, EvidenceRelation.SUPPORTS)
            )
        )
        val second = claim("Complete", links = listOf(ClaimEvidenceLink(ea.id, EvidenceRelation.SUPPORTS)))
        val result = rank(
            listOf(first, second), listOf(ea), listOf(a), listOf(authority(a)),
            current(listOf(first, second))
        )
        val pair = result.pairwiseComparisons.single()
        assertEquals(PairwiseKnowledgeRankingOutcome.INSUFFICIENT_DATA, pair.outcome)
        assertEquals(setOf(missingId), result.profiles.first().unresolvedEvidenceIds)
        assertEquals(
            RankingDimensionRelation.NOT_ASSESSED,
            dimension(pair, KnowledgeRankingDimension.INDEPENDENT_SUPPORTING_GROUPS).relation
        )
    }

    @Test
    fun absentFreshnessForBothClaimsIsNeutralRatherThanMissingData() {
        val first = claim("First")
        val second = claim("Second")
        val pair = rank(
            listOf(first, second), emptyList(), emptyList(), emptyList()
        ).pairwiseComparisons.single()

        assertEquals(
            RankingDimensionRelation.EQUIVALENT,
            dimension(pair, KnowledgeRankingDimension.FRESHNESS).relation
        )
        assertEquals(PairwiseKnowledgeRankingOutcome.EQUIVALENT, pair.outcome)
    }

    @Test
    fun oneMissingFreshnessAssessmentRemainsNotAssessed() {
        val first = claim("First")
        val second = claim("Second")
        val pair = rank(
            listOf(first, second), emptyList(), emptyList(), emptyList(),
            mapOf(first.id to InformationFreshness.VERIFIED_CURRENT_AS_OF)
        ).pairwiseComparisons.single()

        assertEquals(
            RankingDimensionRelation.NOT_ASSESSED,
            dimension(pair, KnowledgeRankingDimension.FRESHNESS).relation
        )
        assertEquals(PairwiseKnowledgeRankingOutcome.INSUFFICIENT_DATA, pair.outcome)
    }

    @Test
    fun notAssessedDimensionTakesPrecedenceOverOpposingPreferences() {
        val source = source("second-claim-source")
        val evidence = evidence(source)
        val missingId = CognitiveId.generate()
        val first = claim(
            "First",
            links = listOf(ClaimEvidenceLink(missingId, EvidenceRelation.SUPPORTS))
        )
        val second = claim(
            "Second",
            links = listOf(ClaimEvidenceLink(evidence.id, EvidenceRelation.SUPPORTS))
        )
        val pair = rank(
            listOf(first, second),
            listOf(evidence),
            listOf(source),
            listOf(authority(source)),
            mapOf(
                first.id to InformationFreshness.VERIFIED_CURRENT_AS_OF,
                second.id to InformationFreshness.SUPERSEDED
            )
        ).pairwiseComparisons.single()

        assertEquals(
            RankingDimensionRelation.SECOND_PREFERRED,
            dimension(pair, KnowledgeRankingDimension.REFERENCE_INTEGRITY).relation
        )
        assertEquals(
            RankingDimensionRelation.FIRST_PREFERRED,
            dimension(pair, KnowledgeRankingDimension.FRESHNESS).relation
        )
        assertEquals(
            RankingDimensionRelation.NOT_ASSESSED,
            dimension(pair, KnowledgeRankingDimension.INDEPENDENT_SUPPORTING_GROUPS).relation
        )
        assertEquals(PairwiseKnowledgeRankingOutcome.INSUFFICIENT_DATA, pair.outcome)
    }

    @Test
    fun authorityCoverageDoesNotFavorAnEmptyClaimOverUnassessedEvidence() {
        val source = source("unassessed-source")
        val item = evidence(source)
        val emptyClaim = claim("No evidence")
        val evidencedClaim = claim(
            "Evidence not yet assessed",
            links = listOf(ClaimEvidenceLink(item.id, EvidenceRelation.SUPPORTS))
        )
        val pair = rank(
            listOf(emptyClaim, evidencedClaim),
            listOf(item),
            listOf(source),
            emptyList()
        ).pairwiseComparisons.single()

        assertEquals(
            RankingDimensionRelation.NOT_ASSESSED,
            dimension(pair, KnowledgeRankingDimension.AUTHORITY_ASSESSMENT_COVERAGE).relation
        )
        assertEquals(PairwiseKnowledgeRankingOutcome.INSUFFICIENT_DATA, pair.outcome)
    }

    @Test
    fun epistemicStatusesAreNotALinearScale() {
        val first = claim("Observation", EpistemicStatus.OBSERVATION)
        val second = claim("Hypothesis", EpistemicStatus.HYPOTHESIS)
        val pair = rank(
            listOf(first, second), emptyList(), emptyList(), emptyList(),
            current(listOf(first, second))
        ).pairwiseComparisons.single()
        assertEquals(
            RankingDimensionRelation.INCOMPARABLE,
            dimension(pair, KnowledgeRankingDimension.EPISTEMIC_STATUS).relation
        )
        assertEquals(PairwiseKnowledgeRankingOutcome.INCOMPARABLE, pair.outcome)
    }

    @Test
    fun authorityRolesAreNotOrderedWithoutDomainPolicy() {
        val a = source("primary")
        val b = source("secondary")
        val ea = evidence(a)
        val eb = evidence(b)
        val first = claim("First", links = listOf(ClaimEvidenceLink(ea.id, EvidenceRelation.SUPPORTS)))
        val second = claim("Second", links = listOf(ClaimEvidenceLink(eb.id, EvidenceRelation.SUPPORTS)))
        val pair = rank(
            listOf(first, second), listOf(ea, eb), listOf(a, b),
            listOf(authority(a, SourceAuthorityRole.PRIMARY), authority(b, SourceAuthorityRole.SECONDARY)),
            current(listOf(first, second))
        ).pairwiseComparisons.single()
        assertEquals(
            RankingDimensionRelation.INCOMPARABLE,
            dimension(pair, KnowledgeRankingDimension.SOURCE_AUTHORITY_PROFILE).relation
        )
        assertEquals(PairwiseKnowledgeRankingOutcome.INCOMPARABLE, pair.outcome)
    }

    @Test
    fun measurementUncertaintyIsNeverAggregatedAcrossDifferentUnits() {
        val a = source("meters")
        val b = source("centimeters")
        val ea = evidence(a, EvidenceKind.MEASUREMENT, 12.0, "m", 0.5)
        val eb = evidence(b, EvidenceKind.MEASUREMENT, 12.0, "cm", 0.5)
        val first = claim("First", links = listOf(ClaimEvidenceLink(ea.id, EvidenceRelation.SUPPORTS)))
        val second = claim("Second", links = listOf(ClaimEvidenceLink(eb.id, EvidenceRelation.SUPPORTS)))
        val result = rank(
            listOf(first, second), listOf(ea, eb), listOf(a, b),
            listOf(authority(a), authority(b)), current(listOf(first, second))
        )
        val pair = result.pairwiseComparisons.single()
        assertEquals(
            RankingDimensionRelation.INCOMPARABLE,
            dimension(pair, KnowledgeRankingDimension.MEASUREMENT_UNCERTAINTY).relation
        )
        assertEquals("m", result.profiles[0].measurementEvidence.single().unit)
        assertEquals("cm", result.profiles[1].measurementEvidence.single().unit)
    }

    @Test
    fun measurementWithoutUncertaintyIsPreservedAsUnknownNotZero() {
        val a = source("measurement-without-uncertainty")
        val item = evidence(a, EvidenceKind.MEASUREMENT, 8.0, "m", null)
        val first = claim("Measured", links = listOf(ClaimEvidenceLink(item.id, EvidenceRelation.SUPPORTS)))
        val second = claim("No measurement")
        val result = rank(
            listOf(first, second), listOf(item), listOf(a), listOf(authority(a)),
            current(listOf(first, second))
        )
        val profile = result.profiles.first().measurementEvidence.single()
        assertEquals(8.0, profile.measuredValue)
        assertEquals(null, profile.uncertainty)
        assertEquals("m", profile.unit)
    }

    @Test
    fun newerRevisionAndTimestampDoNotAutomaticallyDominate() {
        val first = claim("First", revision = 1, recordedAt = Instant.parse("2026-12-01T00:00:00Z"))
        val second = claim("Second", revision = 9, recordedAt = Instant.parse("2026-12-10T00:00:00Z"))
        val result = rank(
            listOf(first, second), emptyList(), emptyList(), emptyList(),
            current(listOf(first, second))
        )
        val pair = result.pairwiseComparisons.single()
        assertEquals(
            RankingDimensionRelation.INCOMPARABLE,
            dimension(pair, KnowledgeRankingDimension.REVISION_AND_TEMPORALITY).relation
        )
        assertEquals(PairwiseKnowledgeRankingOutcome.INCOMPARABLE, pair.outcome)
        assertEquals(setOf(first.id, second.id), result.nonDominatedClaimIds.toSet())
    }

    @Test
    fun anIncomparableDimensionPreventsAFalseDominanceConclusion() {
        val a = source("one-supporting-source")
        val evidenceA = evidence(a)
        val first = claim(
            "Observed proposition",
            EpistemicStatus.OBSERVATION,
            listOf(ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS))
        )
        val second = claim("Hypothesis without evidence", EpistemicStatus.HYPOTHESIS)
        val pair = rank(
            listOf(first, second),
            listOf(evidenceA),
            listOf(a),
            listOf(authority(a)),
            current(listOf(first, second))
        ).pairwiseComparisons.single()
        assertEquals(
            PairwiseKnowledgeRankingOutcome.FIRST_FAVORED_BUT_NOT_DOMINANT,
            pair.outcome
        )
        assertEquals(
            RankingDimensionRelation.FIRST_PREFERRED,
            dimension(pair, KnowledgeRankingDimension.INDEPENDENT_SUPPORTING_GROUPS).relation
        )
        assertEquals(
            RankingDimensionRelation.INCOMPARABLE,
            dimension(pair, KnowledgeRankingDimension.EPISTEMIC_STATUS).relation
        )
    }

    @Test
    fun rankerRejectsClaimsNotPresentInComparisonReport() {
        val first = claim("First")
        val comparison = CognitiveClaimComparator.compare(
            "same", listOf(ClaimComparisonCandidate(first, ClaimPosition.AFFIRMS)),
            emptyMap(), emptyMap(), emptyList(), assessedAt = now
        )
        assertFailsWith<IllegalArgumentException> {
            CognitiveKnowledgeRanker.rank(comparison, listOf(claim("Other")), emptyMap())
        }
    }
}
