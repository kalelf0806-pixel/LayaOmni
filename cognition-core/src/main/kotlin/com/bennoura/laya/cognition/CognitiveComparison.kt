package com.bennoura.laya.cognition

import kotlinx.serialization.Serializable

import java.time.Instant

/**
 * A source's role is assessed for a particular domain, not globally.
 * These labels are descriptive and are deliberately not numerically ranked.
 */
@Serializable
public enum class SourceAuthorityRole {
    PRIMARY,
    SECONDARY,
    TERTIARY,
    UNKNOWN
}

@Serializable
public data class SourceAuthorityAssessment(
    val sourceId: CognitiveId,
    val domain: String,
    val role: SourceAuthorityRole,
    /** Sources sharing this identifier are not counted as independent corroboration. */
    val independenceGroupId: String,
    val rationale: String,
    @Serializable(with = InstantIso8601Serializer::class)
    val assessedAt: Instant,
    val assessmentMethod: String
) {
    init {
        require(domain.isNotBlank()) { "Authority assessment domain must not be blank" }
        require(independenceGroupId.isNotBlank()) { "Independence group must not be blank" }
        require(rationale.isNotBlank()) { "Authority rationale must not be blank" }
        require(assessmentMethod.isNotBlank()) { "Assessment method must not be blank" }
    }
}

@Serializable
public enum class ClaimPosition {
    AFFIRMS,
    DENIES,
    QUALIFIES,
    UNCLASSIFIED
}

/** A claim is grouped only after an explicit proposition-level comparison decision. */
@Serializable
public data class ClaimComparisonCandidate(
    val claim: CognitiveClaim,
    val position: ClaimPosition
)

@Serializable
public data class ClaimEvidenceEvaluation(
    val claimId: CognitiveId,
    /** All resolved supporting evidence, regardless of source lookup or authority assessment. */
    val supportingEvidenceCount: Int,
    /** All resolved contradicting evidence, regardless of source lookup or authority assessment. */
    val contradictingEvidenceCount: Int,
    /** Independence groups are derived only from sources with applicable authority assessments. */
    val independentSupportingSourceGroups: Set<String>,
    val independentContradictingSourceGroups: Set<String>,
    val applicableSourceAuthority: List<SourceAuthorityAssessment>,
    /** Existing sources for which no authority assessment applies to the claim domain. */
    val unassessedSourceIds: Set<CognitiveId>,
    /** Evidence IDs referenced by the claim but absent from evidenceById. */
    val missingEvidenceIds: Set<CognitiveId>,
    /** Source IDs referenced by resolved evidence but absent from sourcesById. */
    val missingSourceIds: Set<CognitiveId>,
    val freshness: FreshnessAssessment?
) {
    public val hasUnassessedSources: Boolean get() = unassessedSourceIds.isNotEmpty()
    public val hasMissingEvidence: Boolean get() = missingEvidenceIds.isNotEmpty()
    public val hasMissingSources: Boolean get() = missingSourceIds.isNotEmpty()
}

/** A pair explicitly marked as taking opposing positions on the same comparison key. */
@Serializable
public data class OpposingClaimPair(
    val firstClaimId: CognitiveId,
    val secondClaimId: CognitiveId
)

@Serializable
public data class ClaimComparisonReport(
    val comparisonKey: String,
    @Serializable(with = InstantIso8601Serializer::class)
    val assessedAt: Instant,
    val candidates: List<ClaimEvidenceEvaluation>,
    val opposingPairs: List<OpposingClaimPair>,
    val notes: List<String>
) {
    init {
        require(comparisonKey.isNotBlank()) { "Comparison key must not be blank" }
        require(candidates.map { it.claimId }.distinct().size == candidates.size) {
            "Comparison report cannot contain duplicate claims"
        }
    }
}

/**
 * Deterministic evidence-structure comparison. It does not decide which claim
 * is true, produce a confidence score, or infer semantic equivalence.
 *
 * The caller must explicitly group claims about the same proposition and
 * provide domain-specific source-authority assessments. Mirrors sharing an
 * independenceGroupId count as one source group, not multiple corroborations.
 * Authority assessments are keyed internally by the composite (sourceId, domain).
 */
public object CognitiveClaimComparator {
    public fun compare(
        comparisonKey: String,
        candidates: List<ClaimComparisonCandidate>,
        evidenceById: Map<CognitiveId, CognitiveEvidence>,
        sourcesById: Map<CognitiveId, CognitiveSource>,
        authorityAssessments: Iterable<SourceAuthorityAssessment>,
        freshnessByClaimId: Map<CognitiveId, FreshnessAssessment> = emptyMap(),
        assessedAt: Instant
    ): ClaimComparisonReport {
        require(comparisonKey.isNotBlank()) { "Comparison key must not be blank" }
        require(candidates.isNotEmpty()) { "At least one claim candidate is required" }
        require(candidates.map { it.claim.id }.distinct().size == candidates.size) {
            "Claim candidates must be unique"
        }
        require(candidates.map { it.claim.domain }.distinct().size == 1) {
            "All candidates must belong to the same explicitly compared domain"
        }
        require(freshnessByClaimId.all { (claimId, freshness) ->
            claimId == freshness.subjectId
        }) { "Freshness assessment map keys must match their subject IDs" }

        val authorityList = authorityAssessments.toList()
        require(authorityList.map { it.sourceId to it.domain }.distinct().size == authorityList.size) {
            "Authority assessments must be unique for each source and domain"
        }
        val authorityBySourceAndDomain = authorityList.associateBy { it.sourceId to it.domain }

        val evaluations = candidates.map { candidate ->
            val supportingGroups = linkedSetOf<String>()
            val contradictingGroups = linkedSetOf<String>()
            val applicableAuthorities = linkedMapOf<CognitiveId, SourceAuthorityAssessment>()
            val unassessedSources = linkedSetOf<CognitiveId>()
            val missingEvidence = linkedSetOf<CognitiveId>()
            val missingSources = linkedSetOf<CognitiveId>()
            var supportingCount = 0
            var contradictingCount = 0

            candidate.claim.evidence.forEach { link ->
                val evidence = evidenceById[link.evidenceId]
                if (evidence == null) {
                    missingEvidence += link.evidenceId
                } else {
                    // Count resolved evidence independently of source integrity
                    // and authority evaluation; those are separate report dimensions.
                    when (link.relation) {
                        EvidenceRelation.SUPPORTS -> supportingCount += 1
                        EvidenceRelation.CONTRADICTS -> contradictingCount += 1
                    }

                    val source = sourcesById[evidence.sourceId]
                    if (source == null) {
                        missingSources += evidence.sourceId
                    } else {
                        val assessment = authorityBySourceAndDomain[
                            evidence.sourceId to candidate.claim.domain
                        ]
                        if (assessment == null) {
                            unassessedSources += evidence.sourceId
                        } else {
                            applicableAuthorities[evidence.sourceId] = assessment
                            when (link.relation) {
                                EvidenceRelation.SUPPORTS ->
                                    supportingGroups += assessment.independenceGroupId
                                EvidenceRelation.CONTRADICTS ->
                                    contradictingGroups += assessment.independenceGroupId
                            }
                        }
                    }
                }
            }

            ClaimEvidenceEvaluation(
                claimId = candidate.claim.id,
                supportingEvidenceCount = supportingCount,
                contradictingEvidenceCount = contradictingCount,
                independentSupportingSourceGroups = supportingGroups,
                independentContradictingSourceGroups = contradictingGroups,
                applicableSourceAuthority = applicableAuthorities.values.toList(),
                unassessedSourceIds = unassessedSources,
                missingEvidenceIds = missingEvidence,
                missingSourceIds = missingSources,
                freshness = freshnessByClaimId[candidate.claim.id]
            )
        }

        val opposingPairs = buildList {
            for (i in candidates.indices) {
                for (j in i + 1 until candidates.size) {
                    val first = candidates[i]
                    val second = candidates[j]
                    val opposing = first.position == ClaimPosition.AFFIRMS &&
                        second.position == ClaimPosition.DENIES ||
                        first.position == ClaimPosition.DENIES &&
                        second.position == ClaimPosition.AFFIRMS
                    if (opposing) {
                        add(OpposingClaimPair(first.claim.id, second.claim.id))
                    }
                }
            }
        }

        val notes = buildList {
            add("This report compares evidence structure; it does not establish truth.")
            add("Source authority is domain-specific and is not converted into a universal numeric score.")
            add("Repeated or mirrored sources sharing an independence group count as one group.")
            if (opposingPairs.isNotEmpty()) {
                add("Opposing positions are present and require substantive review.")
            }
            if (evaluations.any { it.hasMissingEvidence }) {
                add("Some evidence references could not be resolved.")
            }
            if (evaluations.any { it.hasMissingSources }) {
                add("Some resolved evidence references sources that could not be found; provenance integrity requires review.")
            }
            if (evaluations.any { it.hasUnassessedSources }) {
                add("Some existing sources lack an applicable authority assessment for this domain.")
            }
            if (evaluations.any { it.freshness == null }) {
                add("Freshness was not supplied for every candidate; absence is not treated as freshness.")
            }
            if (evaluations.any {
                    it.freshness?.status == InformationFreshness.VALIDITY_EXPIRED ||
                        it.freshness?.status == InformationFreshness.SUPERSEDED
                }) {
                add("Some compared claims are expired or superseded; their evidence must not be presented as currently valid without qualification.")
            }
            if (evaluations.any {
                    it.freshness?.status == InformationFreshness.FRESHNESS_UNKNOWN
                }) {
                add("Freshness is unknown for some compared claims; temporal anomalies or insufficient temporal evidence require review.")
            }
        }

        return ClaimComparisonReport(
            comparisonKey = comparisonKey,
            assessedAt = assessedAt,
            candidates = evaluations,
            opposingPairs = opposingPairs,
            notes = notes
        )
    }
}
