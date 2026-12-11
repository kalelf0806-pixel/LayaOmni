package com.bennoura.laya.cognition

import java.time.Instant

public enum class KnowledgeRankingDimension {
    REFERENCE_INTEGRITY,
    AUTHORITY_ASSESSMENT_COVERAGE,
    INDEPENDENT_SUPPORTING_GROUPS,
    INDEPENDENT_CONTRADICTING_GROUPS,
    FRESHNESS,
    EPISTEMIC_STATUS,
    SOURCE_AUTHORITY_PROFILE,
    EVIDENCE_KIND_PROFILE,
    MEASUREMENT_UNCERTAINTY,
    REVISION_AND_TEMPORALITY
}

public enum class RankingDimensionRelation {
    FIRST_PREFERRED,
    SECOND_PREFERRED,
    EQUIVALENT,
    INCOMPARABLE,
    NOT_ASSESSED
}

public enum class PairwiseKnowledgeRankingOutcome {
    FIRST_DOMINATES,
    SECOND_DOMINATES,
    FIRST_FAVORED_BUT_NOT_DOMINANT,
    SECOND_FAVORED_BUT_NOT_DOMINANT,
    TRADE_OFF,
    EQUIVALENT,
    INCOMPARABLE,
    INSUFFICIENT_DATA
}

public data class MeasurementEvidenceProfile(
    val evidenceId: CognitiveId,
    val measuredValue: Double,
    val uncertainty: Double?,
    val unit: String
) {
    init {
        require(measuredValue.isFinite()) { "Measured value must be finite" }
        require(uncertainty == null || uncertainty.isFinite() && uncertainty >= 0.0) {
            "Measurement uncertainty must be finite and non-negative when present"
        }
        require(unit.isNotBlank()) { "Measurement unit must not be blank" }
    }
}

/** Descriptive dimensions for one claim; no aggregate confidence is computed. */
public data class CognitiveKnowledgeRankingProfile(
    val claimId: CognitiveId,
    val epistemicStatus: EpistemicStatus,
    val supportingEvidenceKinds: Map<EvidenceKind, Int>,
    val contradictingEvidenceKinds: Map<EvidenceKind, Int>,
    val measurementEvidence: List<MeasurementEvidenceProfile>,
    val sourceAuthorityRoles: Set<SourceAuthorityRole>,
    val sourceAuthorityAssessments: List<SourceAuthorityAssessment>,
    val independentSupportingSourceGroupCount: Int,
    val independentContradictingSourceGroupCount: Int,
    val unresolvedEvidenceIds: Set<CognitiveId>,
    val unresolvedSourceIds: Set<CognitiveId>,
    val unassessedSourceIds: Set<CognitiveId>,
    val freshness: InformationFreshness?,
    val revision: Int,
    val recordedAt: Instant,
    val validFrom: Instant?,
    val validUntil: Instant?
) {
    init {
        require(revision > 0) { "Claim revision must be positive" }
        require(independentSupportingSourceGroupCount >= 0 &&
            independentContradictingSourceGroupCount >= 0) {
            "Independent source-group counts cannot be negative"
        }
        require(supportingEvidenceKinds.values.all { it > 0 } &&
            contradictingEvidenceKinds.values.all { it > 0 }) {
            "Evidence kind counts must be positive"
        }
        require(measurementEvidence.map { it.evidenceId }.distinct().size ==
            measurementEvidence.size) {
            "Measurement uncertainty evidence references must be unique"
        }
    }
}

public data class RankingDimensionAssessment(
    val dimension: KnowledgeRankingDimension,
    val relation: RankingDimensionRelation,
    val explanation: String
) {
    init {
        require(explanation.isNotBlank()) { "Ranking explanation must not be blank" }
    }
}

public data class PairwiseKnowledgeRanking(
    val firstClaimId: CognitiveId,
    val secondClaimId: CognitiveId,
    val outcome: PairwiseKnowledgeRankingOutcome,
    val dimensions: List<RankingDimensionAssessment>
) {
    init {
        require(firstClaimId != secondClaimId) { "A claim cannot be ranked against itself" }
        require(dimensions.map { it.dimension }.distinct().size == dimensions.size) {
            "A pairwise ranking cannot repeat a dimension"
        }
        require(dimensions.map { it.dimension }.toSet() == KnowledgeRankingDimension.entries.toSet()) {
            "Every ranking dimension must be reported explicitly"
        }
    }
}

public data class CognitiveKnowledgeRankingReport(
    val comparisonKey: String,
    val assessedAt: Instant,
    val profiles: List<CognitiveKnowledgeRankingProfile>,
    val pairwiseComparisons: List<PairwiseKnowledgeRanking>,
    /** Claims not strictly dominated by another candidate; not a truth ranking. */
    val nonDominatedClaimIds: List<CognitiveId>,
    val notes: List<String>
) {
    init {
        require(comparisonKey.isNotBlank()) { "Comparison key must not be blank" }
        val ids = profiles.map { it.claimId }
        require(ids.distinct().size == ids.size) { "Ranking profiles must be unique" }
        require(nonDominatedClaimIds.distinct().size == nonDominatedClaimIds.size &&
            nonDominatedClaimIds.all { it in ids }) {
            "Non-dominated claims must be unique members of the report"
        }
        require(pairwiseComparisons.all {
            it.firstClaimId in ids && it.secondClaimId in ids
        }) { "Pairwise comparisons must reference report candidates" }
        require(notes.none { it.isBlank() }) { "Ranking notes cannot be blank" }
    }
}

/**
 * Produces an explainable partial order from an explicit proposition comparison.
 * No confidence score, universal truth decision or implicit semantic matching
 * is performed.
 */
public object CognitiveKnowledgeRanker {
    public fun rank(
        comparison: ClaimComparisonReport,
        claims: List<CognitiveClaim>,
        evidenceById: Map<CognitiveId, CognitiveEvidence>
    ): CognitiveKnowledgeRankingReport {
        require(claims.isNotEmpty()) { "At least one claim is required" }
        require(claims.map { it.id }.distinct().size == claims.size) {
            "Ranking claims must be unique"
        }
        require(claims.map { it.domain }.distinct().size == 1) {
            "All ranking claims must belong to one explicitly compared domain"
        }
        val evaluations = comparison.candidates.associateBy { it.claimId }
        require(claims.map { it.id }.toSet() == evaluations.keys) {
            "Ranking claims must exactly match the comparison report candidates"
        }
        claims.forEach { claim ->
            val missingIds = requireNotNull(evaluations[claim.id]).missingEvidenceIds
            claim.evidence.forEach { link ->
                require((link.evidenceId in missingIds) == (evidenceById[link.evidenceId] == null)) {
                    "Evidence lookup must match the comparison report snapshot"
                }
            }
        }
        require(evaluations.values.all {
            it.freshness == null || it.freshness.assessedAt == comparison.assessedAt
        }) {
            "Freshness assessments must use the comparison report assessment time"
        }

        val profiles = claims.map { claim ->
            val evaluation = requireNotNull(evaluations[claim.id])
            val supportingKinds = linkedMapOf<EvidenceKind, Int>()
            val contradictingKinds = linkedMapOf<EvidenceKind, Int>()
            val measurements = mutableListOf<MeasurementEvidenceProfile>()

            claim.evidence.forEach { link ->
                val evidence = evidenceById[link.evidenceId] ?: return@forEach
                val counts = when (link.relation) {
                    EvidenceRelation.SUPPORTS -> supportingKinds
                    EvidenceRelation.CONTRADICTS -> contradictingKinds
                }
                counts[evidence.kind] = (counts[evidence.kind] ?: 0) + 1
                if (evidence.measuredValue != null) {
                    measurements += MeasurementEvidenceProfile(
                        evidence.id,
                        evidence.measuredValue,
                        evidence.uncertainty,
                        requireNotNull(evidence.unit) {
                            "Measured evidence must retain its invariant-required unit"
                        }
                    )
                }
            }

            CognitiveKnowledgeRankingProfile(
                claimId = claim.id,
                epistemicStatus = claim.status,
                supportingEvidenceKinds = supportingKinds,
                contradictingEvidenceKinds = contradictingKinds,
                measurementEvidence = measurements,
                sourceAuthorityRoles = evaluation.applicableSourceAuthority.map { it.role }.toSet(),
                sourceAuthorityAssessments = evaluation.applicableSourceAuthority,
                independentSupportingSourceGroupCount = evaluation.independentSupportingSourceGroups.size,
                independentContradictingSourceGroupCount = evaluation.independentContradictingSourceGroups.size,
                unresolvedEvidenceIds = evaluation.missingEvidenceIds,
                unresolvedSourceIds = evaluation.missingSourceIds,
                unassessedSourceIds = evaluation.unassessedSourceIds,
                freshness = evaluation.freshness?.status,
                revision = claim.revision,
                recordedAt = claim.recordedAt,
                validFrom = claim.validFrom,
                validUntil = claim.validUntil
            )
        }

        val pairwise = buildList {
            for (i in profiles.indices) {
                for (j in i + 1 until profiles.size) {
                    add(compareProfiles(profiles[i], profiles[j]))
                }
            }
        }
        val dominatedIds = pairwise.flatMap { pair ->
            when (pair.outcome) {
                PairwiseKnowledgeRankingOutcome.FIRST_DOMINATES -> listOf(pair.secondClaimId)
                PairwiseKnowledgeRankingOutcome.SECOND_DOMINATES -> listOf(pair.firstClaimId)
                else -> emptyList()
            }
        }.toSet()
        val nonDominated = profiles.map { it.claimId }.filterNot { it in dominatedIds }

        val notes = buildList {
            add("This is an explainable partial comparison, not a probability, confidence score or declaration of truth.")
            add("Independent supporting source-group counts describe corroboration structure, not evidence quality.")
            add("Independent contradictory source-group counts are reported as counter-evidence; they are not treated as a penalty for having tested a claim.")
            add("Epistemic status, source authority, evidence kind and measurement uncertainty remain separate, non-universal dimensions.")
            add("A newer revision or timestamp is not treated as more truthful or authoritative.")
            add("Missing data in a potentially decisive dimension prevents a dominance conclusion.")
            if (pairwise.any { it.outcome == PairwiseKnowledgeRankingOutcome.TRADE_OFF }) {
                add("Some candidates have explicit trade-offs; no single winner is fabricated.")
            }
            if (pairwise.any {
                    it.outcome == PairwiseKnowledgeRankingOutcome.FIRST_FAVORED_BUT_NOT_DOMINANT ||
                        it.outcome == PairwiseKnowledgeRankingOutcome.SECOND_FAVORED_BUT_NOT_DOMINANT
                }) {
                add("Some candidates lead on assessed dimensions but remain incomparable on at least one other dimension; dominance is not asserted.")
            }
            if (pairwise.any { it.outcome == PairwiseKnowledgeRankingOutcome.INSUFFICIENT_DATA }) {
                add("Some comparisons have insufficient data; unresolved references or absent assessments require review.")
            }
            if (comparison.opposingPairs.isNotEmpty()) {
                add("Explicitly opposing positions remain subject to substantive review.")
            }
        }

        return CognitiveKnowledgeRankingReport(
            comparisonKey = comparison.comparisonKey,
            assessedAt = comparison.assessedAt,
            profiles = profiles,
            pairwiseComparisons = pairwise,
            nonDominatedClaimIds = nonDominated,
            notes = notes
        )
    }

    private fun compareProfiles(
        first: CognitiveKnowledgeRankingProfile,
        second: CognitiveKnowledgeRankingProfile
    ): PairwiseKnowledgeRanking {
        val firstIncomplete = first.unresolvedEvidenceIds.isNotEmpty() ||
            first.unresolvedSourceIds.isNotEmpty() || first.unassessedSourceIds.isNotEmpty()
        val secondIncomplete = second.unresolvedEvidenceIds.isNotEmpty() ||
            second.unresolvedSourceIds.isNotEmpty() || second.unassessedSourceIds.isNotEmpty()

        val dimensions = listOf(
            compareReferenceIntegrity(first, second),
            compareAuthorityAssessmentCoverage(first, second),
            compareGroupCount(
                KnowledgeRankingDimension.INDEPENDENT_SUPPORTING_GROUPS,
                first.independentSupportingSourceGroupCount,
                second.independentSupportingSourceGroupCount,
                firstIncomplete || secondIncomplete,
                higherIsBetter = true,
                description = "Independent assessed source groups supporting the claim"
            ),
            compareGroupCount(
                KnowledgeRankingDimension.INDEPENDENT_CONTRADICTING_GROUPS,
                first.independentContradictingSourceGroupCount,
                second.independentContradictingSourceGroupCount,
                firstIncomplete || secondIncomplete,
                higherIsBetter = false,
                description = "Independent assessed source groups contradicting the claim"
            ),
            compareFreshness(first.freshness, second.freshness),
            compareEqualOrIncomparable(
                KnowledgeRankingDimension.EPISTEMIC_STATUS,
                first.epistemicStatus,
                second.epistemicStatus,
                "Epistemic statuses are categorical, not a linear scale"
            ),
            compareEqualOrIncomparable(
                KnowledgeRankingDimension.SOURCE_AUTHORITY_PROFILE,
                first.sourceAuthorityRoles,
                second.sourceAuthorityRoles,
                "Authority roles are domain-specific and require an explicit policy before ordering"
            ),
            compareEqualOrIncomparable(
                KnowledgeRankingDimension.EVIDENCE_KIND_PROFILE,
                first.supportingEvidenceKinds.keys to first.contradictingEvidenceKinds.keys,
                second.supportingEvidenceKinds.keys to second.contradictingEvidenceKinds.keys,
                "Evidence kinds are distributions; no universal quality order is assumed"
            ),
            compareEqualOrIncomparable(
                KnowledgeRankingDimension.MEASUREMENT_UNCERTAINTY,
                first.measurementEvidence,
                second.measurementEvidence,
                "Measurement uncertainties retain evidence IDs and units and are not aggregated across unlike measurements"
            ),
            compareEqualOrIncomparable(
                KnowledgeRankingDimension.REVISION_AND_TEMPORALITY,
                listOf(first.revision, first.recordedAt, first.validFrom, first.validUntil),
                listOf(second.revision, second.recordedAt, second.validFrom, second.validUntil),
                "Revision and temporal metadata are exposed, but recency alone does not establish truth"
            )
        )

        val firstPreferred = dimensions.any { it.relation == RankingDimensionRelation.FIRST_PREFERRED }
        val secondPreferred = dimensions.any { it.relation == RankingDimensionRelation.SECOND_PREFERRED }
        val notAssessed = dimensions.any { it.relation == RankingDimensionRelation.NOT_ASSESSED }
        val incomparable = dimensions.any { it.relation == RankingDimensionRelation.INCOMPARABLE }
        val outcome = when {
            notAssessed -> PairwiseKnowledgeRankingOutcome.INSUFFICIENT_DATA
            firstPreferred && secondPreferred -> PairwiseKnowledgeRankingOutcome.TRADE_OFF
            firstPreferred && incomparable -> PairwiseKnowledgeRankingOutcome.FIRST_FAVORED_BUT_NOT_DOMINANT
            secondPreferred && incomparable -> PairwiseKnowledgeRankingOutcome.SECOND_FAVORED_BUT_NOT_DOMINANT
            firstPreferred -> PairwiseKnowledgeRankingOutcome.FIRST_DOMINATES
            secondPreferred -> PairwiseKnowledgeRankingOutcome.SECOND_DOMINATES
            dimensions.all { it.relation == RankingDimensionRelation.EQUIVALENT } ->
                PairwiseKnowledgeRankingOutcome.EQUIVALENT
            else -> PairwiseKnowledgeRankingOutcome.INCOMPARABLE
        }
        return PairwiseKnowledgeRanking(first.claimId, second.claimId, outcome, dimensions)
    }

    private fun compareReferenceIntegrity(
        first: CognitiveKnowledgeRankingProfile,
        second: CognitiveKnowledgeRankingProfile
    ): RankingDimensionAssessment {
        val firstEvidence = first.unresolvedEvidenceIds.size
        val secondEvidence = second.unresolvedEvidenceIds.size
        val firstSources = first.unresolvedSourceIds.size
        val secondSources = second.unresolvedSourceIds.size
        val relation = when {
            firstEvidence == secondEvidence && firstSources == secondSources ->
                RankingDimensionRelation.EQUIVALENT
            firstEvidence <= secondEvidence && firstSources <= secondSources ->
                RankingDimensionRelation.FIRST_PREFERRED
            secondEvidence <= firstEvidence && secondSources <= firstSources ->
                RankingDimensionRelation.SECOND_PREFERRED
            else -> RankingDimensionRelation.INCOMPARABLE
        }
        return RankingDimensionAssessment(
            KnowledgeRankingDimension.REFERENCE_INTEGRITY,
            relation,
            "Missing evidence references: $firstEvidence vs $secondEvidence; missing source references: $firstSources vs $secondSources."
        )
    }

    private fun compareAuthorityAssessmentCoverage(
        first: CognitiveKnowledgeRankingProfile,
        second: CognitiveKnowledgeRankingProfile
    ): RankingDimensionAssessment {
        val firstResolvedEvidenceCount = first.supportingEvidenceKinds.values.sum() +
            first.contradictingEvidenceKinds.values.sum()
        val secondResolvedEvidenceCount = second.supportingEvidenceKinds.values.sum() +
            second.contradictingEvidenceKinds.values.sum()
        val relation = when {
            firstResolvedEvidenceCount == 0 && secondResolvedEvidenceCount == 0 ->
                RankingDimensionRelation.EQUIVALENT
            firstResolvedEvidenceCount == 0 || secondResolvedEvidenceCount == 0 ->
                RankingDimensionRelation.NOT_ASSESSED
            first.unresolvedEvidenceIds.isNotEmpty() || second.unresolvedEvidenceIds.isNotEmpty() ||
                first.unresolvedSourceIds.isNotEmpty() || second.unresolvedSourceIds.isNotEmpty() ->
                RankingDimensionRelation.NOT_ASSESSED
            first.unassessedSourceIds.size < second.unassessedSourceIds.size ->
                RankingDimensionRelation.FIRST_PREFERRED
            first.unassessedSourceIds.size > second.unassessedSourceIds.size ->
                RankingDimensionRelation.SECOND_PREFERRED
            else -> RankingDimensionRelation.EQUIVALENT
        }
        return RankingDimensionAssessment(
            KnowledgeRankingDimension.AUTHORITY_ASSESSMENT_COVERAGE,
            relation,
            "Unassessed existing sources: ${first.unassessedSourceIds.size} vs ${second.unassessedSourceIds.size}; resolved evidence: $firstResolvedEvidenceCount vs $secondResolvedEvidenceCount."
        )
    }

    private fun compareLower(
        dimension: KnowledgeRankingDimension,
        first: Int,
        second: Int,
        description: String
    ): RankingDimensionAssessment {
        val relation = when {
            first < second -> RankingDimensionRelation.FIRST_PREFERRED
            first > second -> RankingDimensionRelation.SECOND_PREFERRED
            else -> RankingDimensionRelation.EQUIVALENT
        }
        return RankingDimensionAssessment(dimension, relation, "$description: $first vs $second.")
    }

    private fun compareGroupCount(
        dimension: KnowledgeRankingDimension,
        first: Int,
        second: Int,
        incomplete: Boolean,
        higherIsBetter: Boolean,
        description: String
    ): RankingDimensionAssessment {
        if (incomplete) {
            return RankingDimensionAssessment(
                dimension,
                RankingDimensionRelation.NOT_ASSESSED,
                "$description cannot be compared while evidence, source or authority references remain incomplete."
            )
        }
        val relation = when {
            first == second -> RankingDimensionRelation.EQUIVALENT
            !higherIsBetter -> RankingDimensionRelation.INCOMPARABLE
            first > second -> RankingDimensionRelation.FIRST_PREFERRED
            else -> RankingDimensionRelation.SECOND_PREFERRED
        }
        return RankingDimensionAssessment(dimension, relation, "$description: $first vs $second.")
    }

    private fun compareFreshness(
        first: InformationFreshness?,
        second: InformationFreshness?
    ): RankingDimensionAssessment {
        val stale = setOf(InformationFreshness.VALIDITY_EXPIRED, InformationFreshness.SUPERSEDED)
        val relation = when {
            first == null && second == null -> RankingDimensionRelation.EQUIVALENT
            first == null || second == null -> RankingDimensionRelation.NOT_ASSESSED
            first == second -> RankingDimensionRelation.EQUIVALENT
            first == InformationFreshness.VERIFIED_CURRENT_AS_OF && second in stale ->
                RankingDimensionRelation.FIRST_PREFERRED
            second == InformationFreshness.VERIFIED_CURRENT_AS_OF && first in stale ->
                RankingDimensionRelation.SECOND_PREFERRED
            else -> RankingDimensionRelation.INCOMPARABLE
        }
        return RankingDimensionAssessment(
            KnowledgeRankingDimension.FRESHNESS,
            relation,
            "Only verified-current versus expired/superseded is directionally compared; received $first vs $second."
        )
    }

    private fun <T> compareEqualOrIncomparable(
        dimension: KnowledgeRankingDimension,
        first: T,
        second: T,
        description: String
    ): RankingDimensionAssessment {
        val relation = if (first == second) {
            RankingDimensionRelation.EQUIVALENT
        } else {
            RankingDimensionRelation.INCOMPARABLE
        }
        return RankingDimensionAssessment(dimension, relation, "$description: $relation.")
    }
}
