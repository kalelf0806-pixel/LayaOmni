package com.bennoura.laya.cognition

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CognitiveTemporalTest {
    private val subjectId = CognitiveId.generate()
    private val t0 = Instant.parse("2026-01-01T10:00:00Z")
    private val t1 = Instant.parse("2026-01-02T10:00:00Z")
    private val t2 = Instant.parse("2026-01-03T10:00:00Z")
    private val t3 = Instant.parse("2026-01-04T10:00:00Z")

    @Test
    fun keepsEventAcquisitionRecordingAndVerificationTimesDistinct() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId, occurredAt = t0, acquiredAt = t1,
            recordedAt = t2, lastVerifiedAt = t2
        )
        assertEquals(t0, record.occurredAt)
        assertEquals(t1, record.acquiredAt)
        assertEquals(t2, record.recordedAt)
        assertEquals(t2, record.lastVerifiedAt)
    }

    @Test
    fun newerSourceModificationMeansPreviouslyVerifiedInformationMayBeStale() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId, sourceModifiedAt = t2, acquiredAt = t1,
            recordedAt = t2, lastVerifiedAt = t1
        )
        val assessment = CognitiveFreshnessEvaluator.assess(record, t2)
        assertEquals(InformationFreshness.SOURCE_CHANGED_AFTER_VERIFICATION, assessment.status)
        assertEquals(t2, assessment.basisAt)
    }

    @Test
    fun verifiedInformationCanBeCurrentAtAnExplicitAssessmentTime() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId, sourceModifiedAt = t1, acquiredAt = t1,
            recordedAt = t2, lastVerifiedAt = t2
        )
        val assessment = CognitiveFreshnessEvaluator.assess(record, t2)
        assertEquals(InformationFreshness.VERIFIED_CURRENT_AS_OF, assessment.status)
    }

    @Test
    fun callerPolicyCanMarkVerificationOverdueWithoutGlobalFixedTtl() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId, recordedAt = t1, lastVerifiedAt = t1
        )
        val assessment = CognitiveFreshnessEvaluator.assess(
            record, t2, maxVerificationAge = Duration.ofHours(12)
        )
        assertEquals(InformationFreshness.VERIFICATION_OVERDUE, assessment.status)
    }

    @Test
    fun noVerificationIsNotAssumedToBeCurrentEvenWhenAcquisitionIsRecent() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId, acquiredAt = t2, recordedAt = t2
        )
        val assessment = CognitiveFreshnessEvaluator.assess(record, t2)
        assertEquals(InformationFreshness.NOT_YET_VERIFIED, assessment.status)
    }

    @Test
    fun futureEventTimestampsAreReportedAsUnknownInsteadOfBeingTrusted() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId,
            sourceModifiedAt = t3,
            acquiredAt = t2,
            recordedAt = t2,
            lastVerifiedAt = t2
        )
        val assessment = CognitiveFreshnessEvaluator.assess(record, t2)
        assertEquals(InformationFreshness.FRESHNESS_UNKNOWN, assessment.status)
        assertEquals(listOf("sourceModifiedAt"), assessment.futureTimestampFields)
        assertTrue(assessment.explanation.contains("clock skew"))
    }

    @Test
    fun futureRecordedAndVerificationTimesAreBothExposed() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId,
            acquiredAt = t2,
            recordedAt = t3,
            lastVerifiedAt = t3
        )
        val assessment = CognitiveFreshnessEvaluator.assess(record, t2)
        assertEquals(InformationFreshness.FRESHNESS_UNKNOWN, assessment.status)
        assertEquals(listOf("recordedAt", "lastVerifiedAt"), assessment.futureTimestampFields)
    }

    @Test
    fun futureSupersessionTimestampIsReportedAsAnEventAnomaly() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId,
            recordedAt = t1,
            lastVerifiedAt = t1,
            supersededAt = t3
        )
        val assessment = CognitiveFreshnessEvaluator.assess(record, t2)
        assertEquals(InformationFreshness.FRESHNESS_UNKNOWN, assessment.status)
        assertEquals(listOf("supersededAt"), assessment.futureTimestampFields)
        assertEquals(t3, record.supersededAt)
    }

    @Test
    fun supersessionWithinClockSkewToleranceIsStillTreatedAsEffective() {
        val superseded = t2.plusNanos(100)
        val record = CognitiveTemporalRecord(
            subjectId = subjectId,
            recordedAt = t1,
            lastVerifiedAt = t1,
            supersededAt = superseded
        )
        val assessment = CognitiveFreshnessEvaluator.assess(
            record, t2, clockSkewTolerance = Duration.ofNanos(500)
        )
        assertEquals(InformationFreshness.SUPERSEDED, assessment.status)
        assertEquals(superseded, assessment.basisAt)
        assertTrue(assessment.futureTimestampFields.isEmpty())
    }

    @Test
    fun clockSkewToleranceAcceptsFutureEventWithinInclusiveBoundary() {
        val withinTolerance = t2.plusNanos(500)
        val record = CognitiveTemporalRecord(
            subjectId = subjectId,
            recordedAt = t1,
            lastVerifiedAt = withinTolerance
        )
        val assessment = CognitiveFreshnessEvaluator.assess(
            record,
            t2,
            clockSkewTolerance = Duration.ofNanos(500)
        )
        assertEquals(InformationFreshness.VERIFIED_CURRENT_AS_OF, assessment.status)
        assertTrue(assessment.futureTimestampFields.isEmpty())
        assertEquals(withinTolerance, record.lastVerifiedAt)
    }

    @Test
    fun clockSkewBeyondToleranceIsReportedWithoutChangingTimestamp() {
        val future = t2.plusNanos(501)
        val record = CognitiveTemporalRecord(
            subjectId = subjectId,
            recordedAt = t1,
            lastVerifiedAt = future
        )
        val assessment = CognitiveFreshnessEvaluator.assess(
            record,
            t2,
            clockSkewTolerance = Duration.ofNanos(500)
        )
        assertEquals(InformationFreshness.FRESHNESS_UNKNOWN, assessment.status)
        assertEquals(listOf("lastVerifiedAt"), assessment.futureTimestampFields)
        assertEquals(future, record.lastVerifiedAt)
    }

    @Test
    fun zeroClockSkewTolerancePreservesStrictDefaultBehavior() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId,
            recordedAt = t1,
            lastVerifiedAt = t2.plusNanos(1)
        )
        val assessment = CognitiveFreshnessEvaluator.assess(record, t2)
        assertEquals(InformationFreshness.FRESHNESS_UNKNOWN, assessment.status)
        assertEquals(listOf("lastVerifiedAt"), assessment.futureTimestampFields)
    }

    @Test
    fun futureValidityStartRemainsNotYetValidRatherThanClockSkew() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId, recordedAt = t1,
            lastVerifiedAt = t1, validFrom = t3
        )
        val assessment = CognitiveFreshnessEvaluator.assess(record, t2)
        assertEquals(InformationFreshness.NOT_YET_VALID, assessment.status)
    }

    @Test
    fun validityAndSupersessionTakePrecedenceWhenEventTimesAreConsistent() {
        val expired = CognitiveTemporalRecord(
            subjectId = subjectId, recordedAt = t0,
            lastVerifiedAt = t0, validUntil = t1
        )
        assertEquals(
            InformationFreshness.VALIDITY_EXPIRED,
            CognitiveFreshnessEvaluator.assess(expired, t2).status
        )
        val replaced = expired.copy(supersededAt = t1)
        assertEquals(
            InformationFreshness.SUPERSEDED,
            CognitiveFreshnessEvaluator.assess(replaced, t2).status
        )
    }

    @Test
    fun rejectsInvalidValidityRangeAndNegativeVerificationInterval() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveTemporalRecord(
                subjectId = subjectId, recordedAt = t0, validFrom = t2, validUntil = t1
            )
        }
        assertFailsWith<IllegalArgumentException> {
            CognitiveFreshnessEvaluator.assess(
                CognitiveTemporalRecord(subjectId = subjectId, recordedAt = t0),
                t1, Duration.ofSeconds(-1)
            )
        }
    }

    @Test
    fun exposesLatestKnownUpdateAsAnOrderingHint() {
        val record = CognitiveTemporalRecord(
            subjectId = subjectId, sourceModifiedAt = t1,
            acquiredAt = t2, recordedAt = t0
        )
        assertEquals(t2, record.latestKnownUpdateAt)
    }
}
