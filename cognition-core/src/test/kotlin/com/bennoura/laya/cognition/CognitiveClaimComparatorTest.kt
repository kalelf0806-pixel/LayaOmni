package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    private fun authority(source: CognitiveSource, group: String) = SourceAuthorityAssessment(
        sourceId = source.id,
        domain = "environment",
        role = SourceAuthorityRole.PRIMARY,
        independenceGroupId = group,
        rationale = "Assessed for this domain and use case.",
        assessedAt = now,
        assessmentMethod = "documented-review-v1"
    )

    @Test
    fun mirroredSourcesCountAsOneIndependentGroupAndRetainAuthorityAssessment() {
        val claim = CognitiveClaim(
            statement = "The measured condition is present.",
            domain = "environment",
            status = EpistemicStatus.CORROBORATED,
            evidence = listOf(
                ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(evidenceMirror.id, EvidenceRelation.SUPPORTS)
            )
        )
        val report = CognitiveClaimComparator.compare(
            comparisonKey = "condition-X",
            candidates = listOf(ClaimComparisonCandidate(claim, ClaimPosition.AFFIRMS)),
            evidenceById = listOf(evidenceA, evidenceMirror).associateBy { it.id },
            sourcesById = listOf(sourceA, sourceMirror).associateBy { it.id },
            authorityBySourceId = mapOf(
                sourceA.id to authority(sourceA, "publisher-record-42"),
                sourceMirror.id to authority(sourceMirror, "publisher-record-42")
            ),
            assessedAt = now
        )
        val result = report.candidates.single()
        assertEquals(2, result.supportingEvidenceCount)
        assertEquals(setOf("publisher-record-42"), result.independentSupportingSourceGroups)
        assertEquals(2, result.applicableSourceAuthority.size)
        assertTrue(result.applicableSourceAuthority.all { it.role == SourceAuthorityRole.PRIMARY })
    }

    @Test
    fun independentEvidenceGroupsRemainDistinct() {
        val claim = CognitiveClaim(
            statement = "The measured condition is present.",
            domain = "environment",
            status = EpistemicStatus.CORROBORATED,
            evidence = listOf(
                ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(evidenceB.id, EvidenceRelation.SUPPORTS)
            )
        )
        val report = CognitiveClaimComparator.compare(
            comparisonKey = "condition-X",
            candidates = listOf(ClaimComparisonCandidate(claim, ClaimPosition.AFFIRMS)),
            evidenceById = listOf(evidenceA, evidenceB).associateBy { it.id },
            sourcesById = listOf(sourceA, sourceB).associateBy { it.id },
            authorityBySourceId = mapOf(
                sourceA.id to authority(sourceA, "publisher-A"),
                sourceB.id to authority(sourceB, "instrument-B")
            ),
            assessedAt = now
        )
        assertEquals(2, report.candidates.single().independentSupportingSourceGroups.size)
    }

    @Test
    fun explicitlyOpposingClaimsAreFlaggedWithoutSelectingAWinner() {
        val affirmative = CognitiveClaim(
            statement = "Condition X is present.",
            domain = "environment",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList()
        )
        val negative = CognitiveClaim(
            statement = "Condition X is absent.",
            domain = "environment",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList()
        )
        val report = CognitiveClaimComparator.compare(
            comparisonKey = "condition-X",
            candidates = listOf(
                ClaimComparisonCandidate(affirmative, ClaimPosition.AFFIRMS),
                ClaimComparisonCandidate(negative, ClaimPosition.DENIES)
            ),
            evidenceById = emptyMap(),
            sourcesById = emptyMap(),
            authorityBySourceId = emptyMap(),
            assessedAt = now
        )
        assertEquals(1, report.opposingPairs.size)
        assertEquals(2, report.candidates.size)
        assertTrue(report.notes.any { it.contains("does not establish truth") })
    }

    @Test
    fun missingEvidenceAndUnassessedSourcesRemainVisible() {
        val missingId = CognitiveId.generate()
        val claim = CognitiveClaim(
            statement = "A claim with incomplete provenance.",
            domain = "environment",
            status = EpistemicStatus.OBSERVATION,
            evidence = listOf(
                ClaimEvidenceLink(missingId, EvidenceRelation.SUPPORTS),
                ClaimEvidenceLink(evidenceA.id, EvidenceRelation.SUPPORTS)
            )
        )
        val report = CognitiveClaimComparator.compare(
            comparisonKey = "incomplete",
            candidates = listOf(ClaimComparisonCandidate(claim, ClaimPosition.UNCLASSIFIED)),
            evidenceById = mapOf(evidenceA.id to evidenceA),
            sourcesById = emptyMap(),
            authorityBySourceId = emptyMap(),
            assessedAt = now
        )
        val result = report.candidates.single()
        assertTrue(result.hasMissingEvidence)
        assertTrue(result.hasUnassessedSources)
        assertFalse(result.independentSupportingSourceGroups.isNotEmpty())
    }

    @Test
    fun rejectsCandidatesFromDifferentDomainsAndDuplicateClaims() {
        val first = CognitiveClaim(
            statement = "First.", domain = "environment",
            status = EpistemicStatus.HYPOTHESIS, evidence = emptyList()
        )
        val second = CognitiveClaim(
            statement = "Second.", domain = "medicine",
            status = EpistemicStatus.HYPOTHESIS, evidence = emptyList()
        )
        fun compare(candidates: List<ClaimComparisonCandidate>) =
            CognitiveClaimComparator.compare(
                "explicit-group", candidates, emptyMap(), emptyMap(), emptyMap(), assessedAt = now
            )
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            compare(listOf(
                ClaimComparisonCandidate(first, ClaimPosition.AFFIRMS),
                ClaimComparisonCandidate(second, ClaimPosition.DENIES)
            ))
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            compare(listOf(
                ClaimComparisonCandidate(first, ClaimPosition.AFFIRMS),
                ClaimComparisonCandidate(first, ClaimPosition.DENIES)
            ))
        }
    }
}
