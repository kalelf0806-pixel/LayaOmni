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
    val explanation: String
) {
    init {
        require(explanation.isNotBlank()) { "Freshness explanation must not be blank" }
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
            explanation: String
        ) = FreshnessAssessment(record.subjectId, status, asOf, basisAt, explanation)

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
