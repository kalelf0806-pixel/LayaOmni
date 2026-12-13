package com.bennoura.laya.cognition

import kotlinx.serialization.Serializable

import java.time.Instant

/** Describes where information originated; a source alone is not evidence. */
@Serializable
public enum class CognitiveSourceKind {
    DOCUMENT,
    PUBLICATION,
    INTERACTION,
    INSTRUMENT,
    EXTERNAL_SERVICE,
    MODEL_OUTPUT,
    TOOL_OUTPUT,
    HUMAN_TESTIMONY,
    UNKNOWN
}

/** Stable, attributable origin for one or more evidence items. */
@Serializable
public data class CognitiveSource(
    val id: CognitiveId = CognitiveId.generate(),
    val kind: CognitiveSourceKind,
    val locator: String,
    val title: String? = null,
    val version: String? = null,
    val fingerprint: String? = null,
    val authorOrPublisher: String? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val publishedAt: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val acquiredAt: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val accessedAt: Instant? = null,
    val rights: String? = null
) {
    init {
        require(locator.isNotBlank()) { "Source locator must not be blank" }
        require(title == null || title.isNotBlank()) { "Source title must not be blank when present" }
        require(version == null || version.isNotBlank()) { "Source version must not be blank when present" }
        require(fingerprint == null || fingerprint.isNotBlank()) { "Source fingerprint must not be blank when present" }
    }
}

@Serializable
public enum class EvidenceKind {
    EXCERPT,
    MEASUREMENT,
    OBSERVATION,
    TESTIMONY,
    EXPERIMENTAL_RESULT,
    DATASET_RECORD
}

/**
 * A precise, locatable item from a source. Measurement values are expressed
 * in an explicit unit; uncertainty is optional but, when supplied, non-negative.
 */
@Serializable
public data class CognitiveEvidence(
    val id: CognitiveId = CognitiveId.generate(),
    val sourceId: CognitiveId,
    val kind: EvidenceKind,
    val locator: String,
    val content: String? = null,
    val measuredValue: Double? = null,
    val unit: String? = null,
    val uncertainty: Double? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val observedAt: Instant? = null
) {
    init {
        require(locator.isNotBlank()) { "Evidence locator must not be blank" }
        require(content == null || content.isNotBlank()) { "Evidence content must not be blank when present" }
        require(content != null || measuredValue != null) {
            "Evidence must contain text or a measured value"
        }
        require(measuredValue == null || measuredValue.isFinite()) {
            "Measured value must be finite"
        }
        require(measuredValue == null || !unit.isNullOrBlank()) {
            "A measured value must declare its unit"
        }
        require(uncertainty == null || uncertainty.isFinite() && uncertainty >= 0.0) {
            "Uncertainty must be finite and non-negative"
        }
        require(uncertainty == null || measuredValue != null) {
            "Uncertainty can only be attached to a measured value"
        }
    }
}

@Serializable
public enum class EpistemicStatus {
    OBSERVATION,
    TESTIMONY,
    DOCUMENTARY_CONTENT,
    HYPOTHESIS,
    INFERENCE,
    CORROBORATED,
    CONTESTED,
    OBSOLETE
}

@Serializable
public enum class EvidenceRelation {
    SUPPORTS,
    CONTRADICTS
}

/** Typed and traceable link between a claim and one evidence item. */
@Serializable
public data class ClaimEvidenceLink(
    val evidenceId: CognitiveId,
    val relation: EvidenceRelation,
    val rationale: String? = null
) {
    init {
        require(rationale == null || rationale.isNotBlank()) {
            "Link rationale must not be blank when present"
        }
    }
}

/** Common revision contract for canonical records with a numbered content revision. */
public interface CognitiveRevisioned {
    public val revision: Int
}

/**
 * A proposition kept separate from generated answer text and from the
 * observations or documents used to evaluate it.
 */
@Serializable
public data class CognitiveClaim(
    val id: CognitiveId = CognitiveId.generate(),
    val statement: String,
    val domain: String,
    val status: EpistemicStatus,
    val evidence: List<ClaimEvidenceLink>,
    val conceptIds: List<CognitiveId> = emptyList(),
    val scope: String? = null,
    val exceptions: List<String> = emptyList(),
    val schemaVersion: Int = 1,
    override val revision: Int = 1,
    @Serializable(with = InstantIso8601Serializer::class)
    val recordedAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class)
    val validFrom: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val validUntil: Instant? = null
) : CognitiveRevisioned {
    init {
        require(statement.isNotBlank()) { "Claim statement must not be blank" }
        require(domain.isNotBlank()) { "Claim domain must not be blank" }
        require(schemaVersion > 0) { "Schema version must be positive" }
        require(revision > 0) { "Claim revision must be positive" }
        require(evidence.map { it.evidenceId }.distinct().size == evidence.size) {
            "A claim cannot link the same evidence item more than once"
        }
        require(conceptIds.distinct().size == conceptIds.size) {
            "A claim cannot link the same concept more than once"
        }
        require(scope == null || scope.isNotBlank()) {
            "Claim scope must not be blank when present"
        }
        require(exceptions.none { it.isBlank() }) {
            "Claim exceptions cannot contain blank entries"
        }
        require(validFrom == null || validUntil == null || !validUntil.isBefore(validFrom)) {
            "Claim validity end cannot precede its start"
        }
        when (status) {
            EpistemicStatus.CORROBORATED -> require(
                evidence.any { it.relation == EvidenceRelation.SUPPORTS }
            ) { "A corroborated claim requires at least one supporting evidence item" }
            EpistemicStatus.CONTESTED -> require(
                evidence.any { it.relation == EvidenceRelation.CONTRADICTS }
            ) { "A contested claim requires at least one contradicting evidence item" }
            else -> Unit
        }
    }
}
