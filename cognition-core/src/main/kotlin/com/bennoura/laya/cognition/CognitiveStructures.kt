package com.bennoura.laya.cognition

import kotlinx.serialization.Serializable

import java.net.URI
import java.time.Instant

@Serializable
public enum class InferenceMethod {
    DEDUCTION,
    INDUCTION,
    ABDUCTION,
    CAUSAL_ANALYSIS,
    ANALOGY,
    CALCULATION,
    STATISTICAL_MODEL,
    SIMULATION,
    OTHER
}

@Serializable
public enum class InferenceValidationStatus {
    UNVALIDATED,
    REVIEWED,
    REPRODUCED,
    REJECTED,
    SUPERSEDED
}

@Serializable
public data class InferenceCost(
    val elapsedMillis: Long? = null,
    val energyJoules: Double? = null
) {
    init {
        require(elapsedMillis == null || elapsedMillis >= 0) {
            "Elapsed time must be non-negative"
        }
        require(energyJoules == null || energyJoules.isFinite() && energyJoules >= 0.0) {
            "Energy cost must be finite and non-negative"
        }
    }
}

/** Reproducible account of how a conclusion was derived from explicit premises. */
@Serializable
public data class CognitiveInference(
    val id: CognitiveId = CognitiveId.generate(),
    val conclusionClaimId: CognitiveId,
    val premiseClaimIds: List<CognitiveId>,
    val premiseEvidenceIds: List<CognitiveId>,
    val method: InferenceMethod,
    val algorithmOrModel: String? = null,
    val algorithmOrModelVersion: String? = null,
    val assumptions: List<String> = emptyList(),
    val parameters: Map<String, String> = emptyMap(),
    val limitations: List<String> = emptyList(),
    val resultSummary: String,
    val uncertainty: Double? = null,
    val cost: InferenceCost? = null,
    val status: InferenceValidationStatus = InferenceValidationStatus.UNVALIDATED,
    @Serializable(with = InstantIso8601Serializer::class)
    val createdAt: Instant,
    val schemaVersion: Int = 1
) {
    init {
        require(premiseClaimIds.isNotEmpty() || premiseEvidenceIds.isNotEmpty()) {
            "An inference must identify at least one premise"
        }
        require(premiseClaimIds.distinct().size == premiseClaimIds.size) {
            "Premise claim references must be unique"
        }
        require(premiseEvidenceIds.distinct().size == premiseEvidenceIds.size) {
            "Premise evidence references must be unique"
        }
        require(conclusionClaimId !in premiseClaimIds) {
            "A conclusion cannot be its own premise"
        }
        require(algorithmOrModel == null || algorithmOrModel.isNotBlank()) {
            "Algorithm or model name must not be blank when present"
        }
        require(algorithmOrModelVersion == null || algorithmOrModelVersion.isNotBlank()) {
            "Algorithm or model version must not be blank when present"
        }
        require(method !in setOf(InferenceMethod.STATISTICAL_MODEL, InferenceMethod.SIMULATION) ||
            !algorithmOrModel.isNullOrBlank()) {
            "Statistical and simulation inferences must identify the model or engine"
        }
        require(assumptions.none { it.isBlank() } && limitations.none { it.isBlank() }) {
            "Assumptions and limitations cannot contain blank entries"
        }
        require(parameters.all { (key, value) -> key.isNotBlank() && value.isNotBlank() }) {
            "Inference parameter names and values must not be blank"
        }
        require(resultSummary.isNotBlank()) { "Inference result summary must not be blank" }
        require(uncertainty == null || uncertainty.isFinite() && uncertainty >= 0.0) {
            "Inference uncertainty must be finite and non-negative"
        }
        require(schemaVersion > 0) { "Schema version must be positive" }
    }
}

@Serializable
public data class EpisodeAction(
    val description: String,
    val outcome: String? = null
) {
    init {
        require(description.isNotBlank()) { "Action description must not be blank" }
        require(outcome == null || outcome.isNotBlank()) { "Action outcome must not be blank when present" }
    }
}

@Serializable
public data class EpisodeConsequence(
    val description: String,
    val evidenceId: CognitiveId? = null
) {
    init {
        require(description.isNotBlank()) { "Consequence description must not be blank" }
    }
}

@Serializable
public data class CalibrationReference(
    val instrumentId: String,
    val calibrationId: String,
    @Serializable(with = InstantIso8601Serializer::class)
    val calibratedAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class)
    val validUntil: Instant? = null
) {
    init {
        require(instrumentId.isNotBlank() && calibrationId.isNotBlank()) {
            "Calibration must identify its instrument and calibration record"
        }
        require(validUntil == null || !validUntil.isBefore(calibratedAt)) {
            "Calibration validity end cannot precede calibration time"
        }
    }
}

/** Contextual event record; recording an episode does not promote it to knowledge. */
@Serializable
public data class MemoryEpisode(
    val id: CognitiveId = CognitiveId.generate(),
    val kind: String,
    val actorId: String? = null,
    val context: String? = null,
    val objective: String? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val occurredAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class)
    val acquiredAt: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val recordedAt: Instant,
    val evidenceIds: List<CognitiveId> = emptyList(),
    val actions: List<EpisodeAction> = emptyList(),
    val consequences: List<EpisodeConsequence> = emptyList(),
    val calibration: List<CalibrationReference> = emptyList(),
    val schemaVersion: Int = 1
) {
    init {
        require(kind.isNotBlank()) { "Episode kind must not be blank" }
        require(actorId == null || actorId.isNotBlank()) { "Actor ID must not be blank when present" }
        require(context == null || context.isNotBlank()) { "Episode context must not be blank when present" }
        require(objective == null || objective.isNotBlank()) { "Episode objective must not be blank when present" }
        require(evidenceIds.distinct().size == evidenceIds.size) { "Episode evidence references must be unique" }
        require(schemaVersion > 0) { "Schema version must be positive" }
    }
}

@Serializable
public data class CognitiveConcept(
    val id: CognitiveId = CognitiveId.generate(),
    val labels: Map<String, String>,
    val definitions: Map<String, String> = emptyMap(),
    val externalUris: Map<String, String> = emptyMap(),
    val schemaVersion: Int = 1,
    override val revision: Int = 1
) : CognitiveRevisioned {
    init {
        require(labels.isNotEmpty() && labels.all { (language, label) ->
            language.isNotBlank() && label.isNotBlank()
        }) { "A concept requires at least one non-blank language label" }
        require(definitions.all { (language, definition) ->
            language.isNotBlank() && definition.isNotBlank()
        }) { "Concept definitions must have language tags and non-blank text" }
        require(externalUris.all { (provider, uri) ->
            provider.isNotBlank() && uri.isNotBlank() &&
                runCatching { URI.create(uri).scheme != null }.getOrDefault(false)
        }) { "External concept references must have a provider and a syntactically valid absolute URI" }
        require(schemaVersion > 0 && revision > 0) { "Concept versions must be positive" }
    }
}

@Serializable
public enum class CognitiveRelationPredicate {
    BROADER_THAN,
    NARROWER_THAN,
    PART_OF,
    HAS_PART,
    SUPPORTS,
    CONTRADICTS,
    DERIVED_FROM,
    OBSERVED_IN,
    VALID_UNDER,
    REPLACES,
    EQUIVALENT_TO,
    USED_BY,
    INSTANCE_OF,
    RELATED_TO
}

@Serializable
public data class RelationProvenance(
    val sourceId: CognitiveId,
    val evidenceId: CognitiveId? = null,
    val rationale: String? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val recordedAt: Instant
) {
    init {
        require(rationale == null || rationale.isNotBlank()) {
            "Relation rationale must not be blank when present"
        }
    }
}

/** A typed edge in the cognitive graph, with its own provenance. */
@Serializable
public data class CognitiveRelation(
    val id: CognitiveId = CognitiveId.generate(),
    val fromId: CognitiveId,
    val toId: CognitiveId,
    val predicate: CognitiveRelationPredicate,
    val provenance: RelationProvenance,
    @Serializable(with = InstantIso8601Serializer::class)
    val validFrom: Instant? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val validUntil: Instant? = null,
    val schemaVersion: Int = 1
) {
    init {
        require(fromId != toId) { "Self-relations are not allowed by this contract" }
        require(validFrom == null || validUntil == null || !validUntil.isBefore(validFrom)) {
            "Relation validity end cannot precede its start"
        }
        require(schemaVersion > 0) { "Schema version must be positive" }
    }
}
