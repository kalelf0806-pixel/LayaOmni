package com.bennoura.laya.cognition

import java.time.Duration
import java.time.Instant

/**
 * Time facts attached to a knowledge item. All values are absolute instants
 * (UTC-based); null means unknown, not "now" and not zero.
 *
 * These timestamps describe different events and must never be substituted
 * for one another.
 */
data class CognitiveTemporalRecord(
    val subjectId: CognitiveId,
    val occurredAt: Instant? = null,
    val sourcePublishedAt: Instant? = null,
    val sourceModifiedAt: Instant? = null,
    val acquiredAt: Instant? = null,
    val recordedAt: Instant,
    val lastVerifiedAt: Instant? = null,
    val validFrom: Instant? = null,
    val validUntil: Instant? = null,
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
    val latestKnownUpdateAt: Instant?
        get() = listOfNotNull(sourceModifiedAt, lastVerifiedAt, acquiredAt).maxOrNull()
}

enum class InformationFreshness {
    VERIFIED_CURRENT_AS_OF,
    SOURCE_CHANGED_AFTER_VERIFICATION,
    VERIFICATION_OVERDUE,
    NOT_YET_VALID,
    VALIDITY_EXPIRED,
    SUPERSEDED,
    NOT_YET_VERIFIED,
    FRESHNESS_UNKNOWN
}

data class FreshnessAssessment(
    val subjectId: CognitiveId,
    val status: InformationFreshness,
    val assessedAt: Instant,
    val basisAt: Instant?,
    val explanation: String,
    /** Timestamp fields later than assessedAt; likely clock skew or invalid source metadata. */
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
 */
object CognitiveFreshnessEvaluator {
    fun assess(
        record: CognitiveTemporalRecord,
        asOf: Instant,
        maxVerificationAge: Duration? = null
    ): FreshnessAssessment {
        require(maxVerificationAge == null || !maxVerificationAge.isNegative) {
            "Maximum verification age must not be negative"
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
        // A value later than the evaluation clock is not silently trusted.
        val futureFields = buildList {
            if (record.occurredAt?.isAfter(asOf) == true) add("occurredAt")
            if (record.sourcePublishedAt?.isAfter(asOf) == true) add("sourcePublishedAt")
            if (record.sourceModifiedAt?.isAfter(asOf) == true) add("sourceModifiedAt")
            if (record.acquiredAt?.isAfter(asOf) == true) add("acquiredAt")
            if (record.recordedAt.isAfter(asOf)) add("recordedAt")
            if (record.lastVerifiedAt?.isAfter(asOf) == true) add("lastVerifiedAt")
        }
        if (futureFields.isNotEmpty()) {
            val futureInstants = buildList {
                record.occurredAt?.takeIf { it.isAfter(asOf) }?.let(::add)
                record.sourcePublishedAt?.takeIf { it.isAfter(asOf) }?.let(::add)
                record.sourceModifiedAt?.takeIf { it.isAfter(asOf) }?.let(::add)
                record.acquiredAt?.takeIf { it.isAfter(asOf) }?.let(::add)
                record.recordedAt.takeIf { it.isAfter(asOf) }?.let(::add)
                record.lastVerifiedAt?.takeIf { it.isAfter(asOf) }?.let(::add)
            }
            return result(
                InformationFreshness.FRESHNESS_UNKNOWN,
                futureInstants.minOrNull(),
                "One or more event timestamps are later than the assessment time; clock skew or inconsistent source metadata must be investigated.",
                futureFields
            )
        }

        if (record.supersededAt != null && !record.supersededAt.isAfter(asOf)) {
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
