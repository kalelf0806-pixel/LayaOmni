package com.bennoura.laya.cognition

import kotlinx.serialization.Serializable

import java.time.Duration
import java.time.Instant

/**
 * Time facts attached to a knowledge item. All values are absolute instants
 * (UTC-based); null means unknown, not "now" and not zero.
 *
 * These timestamps describe different events and must never be substituted
 * for one another. supersededAt records when replacement became effective;
 * a future value is treated as a temporal anomaly, not as a scheduled change.
 */
@Serializable
public data class CognitiveTemporalRecord(
    val subjectId: CognitiveId,
    @Serializable(with = InstantIso8601Serializer::class)
    val occurredAt: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val sourcePublishedAt: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val sourceModifiedAt: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val acquiredAt: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val recordedAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class)
    val lastVerifiedAt: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val validFrom: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val validUntil: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val supersededAt: Instant? = null,
    val schemaVersion: Int = 1
) {
    init {
        require(validFrom == null || validUntil == null || !validUntil.isBefore(validFrom)) {
            "Validity end cannot precede validity start"
        }
        require(schemaVersion > 0) { "Schema version must be positive" }
    }

    /**
     * Most recent timestamp that describes a source update, verification or
     * acquisition. This is an ordering hint, not proof of truth or authority.
     * Raw future timestamps are retained and must be screened by the evaluator.
     */
    public val latestKnownUpdateAt: Instant?
        get() = listOfNotNull(sourceModifiedAt, lastVerifiedAt, acquiredAt).maxOrNull()
}

@Serializable
public enum class InformationFreshness {
    VERIFIED_CURRENT_AS_OF,
    SOURCE_CHANGED_AFTER_VERIFICATION,
    VERIFICATION_OVERDUE,
    NOT_YET_VALID,
    VALIDITY_EXPIRED,
    SUPERSEDED,
    NOT_YET_VERIFIED,
    FRESHNESS_UNKNOWN
}

@Serializable
public data class FreshnessAssessment(
    val subjectId: CognitiveId,
    val status: InformationFreshness,
    @Serializable(with = InstantIso8601Serializer::class)
    val assessedAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class)
    val basisAt: Instant?,
    val explanation: String,
    /** Event timestamp fields later than assessedAt beyond the caller's clock-skew tolerance. */
    val futureTimestampFields: List<String> = emptyList()
) {
    init {
        require(explanation.isNotBlank()) { "Freshness explanation must not be blank" }
        require(futureTimestampFields.distinct().size == futureTimestampFields.size) {
            "Future timestamp field names must be unique"
        }
    }
}

/**
 * Evaluates temporal freshness only. It does not estimate truth, source
 * authority or epistemic confidence. maxVerificationAge is supplied by the
 * caller/domain policy; there is deliberately no universal hard-coded TTL.
 *
 * clockSkewTolerance is also supplied by the caller and defaults to strict
 * comparison. Event timestamps ahead of asOf by no more than this tolerance
 * are not classified as anomalies; their stored values are never changed.
 */
public object CognitiveFreshnessEvaluator {
    public fun assess(
        record: CognitiveTemporalRecord,
        asOf: Instant,
        maxVerificationAge: Duration? = null,
        clockSkewTolerance: Duration = Duration.ZERO
    ): FreshnessAssessment {
        require(maxVerificationAge == null || !maxVerificationAge.isNegative) {
            "Maximum verification age must not be negative"
        }
        require(!clockSkewTolerance.isNegative) {
            "Clock skew tolerance must not be negative"
        }

        fun result(
            status: InformationFreshness,
            basisAt: Instant?,
            explanation: String,
            futureFields: List<String> = emptyList()
        ) = FreshnessAssessment(
            record.subjectId, status, asOf, basisAt, explanation, futureFields
        )

        // These timestamps describe events already said to have happened.
        // supersededAt is included because it records an effective replacement,
        // not a planned validity boundary. Keep names and values in one source
        // of truth so the diagnostic fields cannot drift apart.
        val eventTimestamps = listOf(
            "occurredAt" to record.occurredAt,
            "sourcePublishedAt" to record.sourcePublishedAt,
            "sourceModifiedAt" to record.sourceModifiedAt,
            "acquiredAt" to record.acquiredAt,
            "recordedAt" to record.recordedAt,
            "lastVerifiedAt" to record.lastVerifiedAt,
            "supersededAt" to record.supersededAt
        )
        val futureEvents = eventTimestamps.mapNotNull { (field, instant) ->
            instant
                ?.takeIf {
                    it.isAfter(asOf) &&
                        Duration.between(asOf, it) > clockSkewTolerance
                }
                ?.let { field to it }
        }

        if (futureEvents.isNotEmpty()) {
            return result(
                InformationFreshness.FRESHNESS_UNKNOWN,
                futureEvents.minOf { it.second },
                "One or more event timestamps exceed the assessment time by more than the permitted clock-skew tolerance; clock skew or inconsistent source metadata must be investigated.",
                futureEvents.map { it.first }
            )
        }

        if (record.supersededAt != null &&
            !record.supersededAt.isAfter(asOf.plus(clockSkewTolerance))) {
            return result(
                InformationFreshness.SUPERSEDED,
                record.supersededAt,
                "This record has been superseded."
            )
        }
        if (record.validFrom != null && asOf.isBefore(record.validFrom)) {
            return result(
                InformationFreshness.NOT_YET_VALID,
                record.validFrom,
                "The validity period has not started."
            )
        }
        if (record.validUntil != null && !asOf.isBefore(record.validUntil)) {
            return result(
                InformationFreshness.VALIDITY_EXPIRED,
                record.validUntil,
                "The declared validity period has ended."
            )
        }

        val verifiedAt = record.lastVerifiedAt
            ?: return result(
                InformationFreshness.NOT_YET_VERIFIED,
                record.latestKnownUpdateAt,
                "No verification timestamp is available."
            )

        val sourceModifiedAt = record.sourceModifiedAt
        if (sourceModifiedAt != null && sourceModifiedAt.isAfter(verifiedAt)) {
            return result(
                InformationFreshness.SOURCE_CHANGED_AFTER_VERIFICATION,
                sourceModifiedAt,
                "The source changed after the last verification."
            )
        }

        if (maxVerificationAge != null) {
            val deadline = try {
                verifiedAt.plus(maxVerificationAge)
            } catch (_: ArithmeticException) {
                Instant.MAX
            }
            if (asOf.isAfter(deadline)) {
                return result(
                    InformationFreshness.VERIFICATION_OVERDUE,
                    verifiedAt,
                    "The caller-supplied verification interval has elapsed."
                )
            }
        }

        return result(
            InformationFreshness.VERIFIED_CURRENT_AS_OF,
            verifiedAt,
            "No newer source modification or expired validity is known as of the assessment time."
        )
    }
}
