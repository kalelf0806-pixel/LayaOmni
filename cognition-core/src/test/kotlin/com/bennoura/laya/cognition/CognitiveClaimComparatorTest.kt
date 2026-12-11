package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CognitiveClaimComparatorTest {
    private val now = Instant.parse("2026-12-11T00:00:00Z")
    private val sourceA = CognitiveSource(kind = CognitiveSourceKind.PUBLICATION, locator = "https://example.test/a")
    private val sourceMirror = CognitiveSource(kind = CognitiveSourceKind.EXTERNAL_SERVICE, locator = "https://mirror.test/a")
    private val sourceB = CognitiveSource(kind = CognitiveSourceKind.INSTRUMENT, locator = "sensor://b")
    private val evidenceA = CognitiveEvidence(
        sourceId = sourceA.id, kind = EvidenceKind.EXCERPT, locator = "section-1", content = "Observation A"
    )
    private val evidenceMirror = CognitiveEvidence(
        sourceId = sourceMirror.id, kind = EvidenceKind.EXCERPT, locator = "section-1", content = "Copied observation"
    )
    private val evidenceB = CognitiveEvidence(
        sourceId = sourceB.id, kind = EvidenceKind.MEASUREMENT, locator = "reading-1",
        measuredValue = 12.5, unit = "°C"
    )

    private fun authority(source: CognitiveSource, group: String, domain: String = "environment") =
        SourceAuthorityAssessment(
            sourceId = source.id,
            domain = domain,
            role = SourceAuthorityRole.PRIMARY,
            independenceGroupId = group,
            rationale = "Assessed for this domain and use case.",
            assessedAt = now,
            assessmentMethod = "documented-review-v1"
        )

    private fun claim(
        evidence: List<ClaimEvidenceLink>,
        status: EpistemicStatus = EpistemicStatus.HYPOTHESIS
    ) = CognitiveClaim(
        statement = "The measured condition is present.",
        domain = "environment",
        status = status,
        evidence = evidence,
        recordedAt = Instant.parse("2026-12-11T00:00:00Z")
    )

    private fun compare(
        claim: CognitiveClaim,
        sources: Map<CognitiveId, CognitiveSource>,
        evidence: Map<CognitiveId, CognitiveEvidence>,
        authorities: Iterable<SourceAuthorityAssessment>,
        freshness: Map<CognitiveId, FreshnessAssessment> = emptyMap()
    ) = CognitiveClaimComparator.compare(
        comparisonKey = "condition-X",
        candidates = listOf(ClaimComparisonCandidate(claim, ClaimPosition.AFFIRMS)),
        evidenceById = evidence,
        sourcesById = sources,
        authorityAssessments = authorities,
        freshnessByClaimId = freshness,
        assessedAt = now
    )

    @Test
    fun mirroredSourcesCountAsOneIndependentGroupAndRetainAuthorityAssessment() {
        val claim = claim(
            listOf(
                ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(evidenceMirror.id, EvidenceRelation.SUPPORTS)
            ),
            EpistemicStatus.CORROBORATED
        )
        val report = compare(
            claim,
            listOf(sourceA, sourceMirror).associateBy { it.id },
            listOf(evidenceA, evidenceMirror).associateBy { it.id },
            listOf(
                authority(sourceA, "publisher-record-42"),
                authority(sourceMirror, "publisher-record-42")
            )
        )
        val result = report.candidates.single()
        assertEquals(2, result.supportingEvidenceCount)
        assertEquals(setOf("publisher-record-42"), result.independentSupportingSourceGroups)
        assertEquals(2, result.applicableSourceAuthority.size)
        assertTrue(result.applicableSourceAuthority.all { it.role == SourceAuthorityRole.PRIMARY })
    }

    @Test
    fun independentEvidenceGroupsRemainDistinct() {
        val report = compare(
            claim(listOf(
                ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(evidenceB.id, EvidenceRelation.SUPPORTS)
            ), EpistemicStatus.CORROBORATED),
            listOf(sourceA, sourceB).associateBy { it.id },
            listOf(evidenceA, evidenceMirror, evidenceB).associateBy { it.id },
            listOf(authority(sourceA, "publisher-A"), authority(sourceB, "instrument-B"))
        )
        assertEquals(2, report.candidates.single().independentSupportingSourceGroups.size)
    }

    @Test
    fun explicitlyOpposingClaimsAreFlaggedWithoutSelectingAWinner() {
        val affirmative = claim(emptyList())
        val negative = CognitiveClaim(
            statement = "Condition X is absent.",
            domain = "environment",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = Instant.parse("2026-12-11T00:00:00Z")
        )
        val report = CognitiveClaimComparator.compare(
            comparisonKey = "condition-X",
            candidates = listOf(
                ClaimComparisonCandidate(affirmative, ClaimPosition.AFFIRMS),
                ClaimComparisonCandidate(negative, ClaimPosition.DENIES)
            ),
            evidenceById = emptyMap(),
            sourcesById = emptyMap(),
            authorityAssessments = emptyList(),
            assessedAt = now
        )
        assertEquals(1, report.opposingPairs.size)
        assertEquals(2, report.candidates.size)
        assertTrue(report.notes.any { it.contains("does not establish truth") })
    }

    @Test
    fun resolvedEvidenceIsCountedEvenWhenItsExistingSourceIsNotYetAssessed() {
        val claim = claim(listOf(
            ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS),
            ClaimEvidenceLink(evidenceMirror.id, EvidenceRelation.SUPPORTS),
            ClaimEvidenceLink(evidenceB.id, EvidenceRelation.CONTRADICTS)
        ))
        val report = compare(
            claim,
            listOf(sourceA, sourceMirror, sourceB).associateBy { it.id },
            listOf(evidenceA, evidenceMirror, evidenceB).associateBy { it.id },
            emptyList()
        )
        val result = report.candidates.single()
        assertEquals(2, result.supportingEvidenceCount)
        assertEquals(1, result.contradictingEvidenceCount)
        assertEquals(setOf(sourceA.id, sourceMirror.id, sourceB.id), result.unassessedSourceIds)
        assertTrue(sourceMirror.id in result.unassessedSourceIds)
        assertTrue(result.missingEvidenceIds.isEmpty())
        assertTrue(result.independentSupportingSourceGroups.isEmpty())
        assertTrue(result.independentContradictingSourceGroups.isEmpty())
    }

    @Test
    fun missingEvidenceAndMissingSourceAreReportedSeparatelyFromUnassessedSources() {
        val missingEvidenceId = CognitiveId.generate()
        val missingSourceId = CognitiveId.generate()
        val evidenceWithMissingSource = CognitiveEvidence(
            sourceId = missingSourceId,
            kind = EvidenceKind.EXCERPT,
            locator = "orphaned-source",
            content = "Evidence whose source record is absent"
        )
        val report = compare(
            claim(listOf(
                ClaimEvidenceLink(missingEvidenceId, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(evidenceWithMissingSource.id, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS)
            )),
            mapOf(sourceA.id to sourceA),
            mapOf(evidenceWithMissingSource.id to evidenceWithMissingSource, evidenceA.id to evidenceA),
            emptyList()
        )
        val result = report.candidates.single()
        assertEquals(setOf(missingEvidenceId), result.missingEvidenceIds)
        assertEquals(setOf(missingSourceId), result.missingSourceIds)
        assertEquals(setOf(sourceA.id), result.unassessedSourceIds)
        assertEquals(2, result.supportingEvidenceCount)
        assertTrue(result.hasMissingEvidence)
        assertTrue(result.hasMissingSources)
        assertTrue(result.hasUnassessedSources)
        assertTrue(report.notes.any { it.contains("sources that could not be found") })
    }

    @Test
    fun authorityAssessmentsForDifferentDomainsDoNotCollide() {
        val medicine = authority(sourceA, "medical-primary", "medicine")
        val environment = authority(sourceA, "environment-secondary", "environment").copy(
            role = SourceAuthorityRole.SECONDARY
        )
        val report = compare(
            claim(listOf(ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS))),
            mapOf(sourceA.id to sourceA),
            mapOf(evidenceA.id to evidenceA),
            listOf(medicine, environment)
        )
        val result = report.candidates.single()
        assertEquals(listOf(environment), result.applicableSourceAuthority)
        assertEquals(setOf("environment-secondary"), result.independentSupportingSourceGroups)
    }

    @Test
    fun rejectsDuplicateAuthorityAssessmentForSameSourceAndDomain() {
        val assessment = authority(sourceA, "group-a")
        assertFailsWith<IllegalArgumentException> {
            compare(
                claim(listOf(ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS))),
                mapOf(sourceA.id to sourceA),
                mapOf(evidenceA.id to evidenceA),
                listOf(assessment, assessment.copy(independenceGroupId = "group-b"))
            )
        }
    }

    @Test
    fun rejectsFreshnessMapKeyThatDoesNotMatchItsSubjectId() {
        val claim = claim(emptyList())
        val mismatched = FreshnessAssessment(
            subjectId = CognitiveId.generate(),
            status = InformationFreshness.VALIDITY_EXPIRED,
            assessedAt = now,
            basisAt = now,
            explanation = "Expired."
        )
        assertFailsWith<IllegalArgumentException> {
            compare(claim, emptyMap(), emptyMap(), emptyList(), mapOf(claim.id to mismatched))
        }
    }

    @Test
    fun notesExpiredSupersededAndUnknownFreshnessWithoutChangingComparisonOutcome() {
        val expiredClaim = claim(emptyList())
        val unknownClaim = CognitiveClaim(
            statement = "A second proposition.",
            domain = "environment",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = Instant.parse("2026-12-11T00:00:00Z")
        )
        val expired = FreshnessAssessment(
            subjectId = expiredClaim.id,
            status = InformationFreshness.SUPERSEDED,
            assessedAt = now,
            basisAt = now,
            explanation = "Superseded."
        )
        val unknown = FreshnessAssessment(
            subjectId = unknownClaim.id,
            status = InformationFreshness.FRESHNESS_UNKNOWN,
            assessedAt = now,
            basisAt = null,
            explanation = "Temporal anomaly."
        )
        val report = CognitiveClaimComparator.compare(
            comparisonKey = "condition-X",
            candidates = listOf(
                ClaimComparisonCandidate(expiredClaim, ClaimPosition.AFFIRMS),
                ClaimComparisonCandidate(unknownClaim, ClaimPosition.DENIES)
            ),
            evidenceById = emptyMap(),
            sourcesById = emptyMap(),
            authorityAssessments = emptyList(),
            freshnessByClaimId = mapOf(expiredClaim.id to expired, unknownClaim.id to unknown),
            assessedAt = now
        )
        assertTrue(report.notes.any { it.contains("expired or superseded") })
        assertTrue(report.notes.any { it.contains("Freshness is unknown") })
        assertEquals(1, report.opposingPairs.size)
        assertEquals(InformationFreshness.SUPERSEDED, report.candidates[0].freshness?.status)
    }

    @Test
    fun rejectsCandidatesFromDifferentDomainsAndDuplicateClaims() {
        val first = claim(emptyList())
        val second = CognitiveClaim(
            statement = "Second.",
            domain = "medicine",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = Instant.parse("2026-12-11T00:00:00Z")
        )
        fun compareCandidates(candidates: List<ClaimComparisonCandidate>) =
            CognitiveClaimComparator.compare(
                "explicit-group", candidates, emptyMap(), emptyMap(),
                emptyList(), assessedAt = now
            )
        assertFailsWith<IllegalArgumentException> {
            compareCandidates(listOf(
                ClaimComparisonCandidate(first, ClaimPosition.AFFIRMS),
                ClaimComparisonCandidate(second, ClaimPosition.DENIES)
            ))
        }
        assertFailsWith<IllegalArgumentException> {
            compareCandidates(listOf(
                ClaimComparisonCandidate(first, ClaimPosition.AFFIRMS),
                ClaimComparisonCandidate(first, ClaimPosition.DENIES)
            ))
        }
    }
}
