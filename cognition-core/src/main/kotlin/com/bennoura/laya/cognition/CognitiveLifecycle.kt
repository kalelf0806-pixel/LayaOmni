package com.bennoura.laya.cognition

import kotlinx.serialization.Serializable

import java.time.Instant

/**
 * Immutable audit metadata for one version of a cognitive object.
 * A new revision points to the preceding revision; prior revisions are never
 * rewritten by this model.
 */
@Serializable
public enum class RevisionChangeKind {
    CREATED,
    UPDATED,
    CORRECTED,
    SUPERSEDED,
    INVALIDATED
}

@Serializable
public data class CognitiveRevision(
    val id: CognitiveId = CognitiveId.generate(),
    val subjectId: CognitiveId,
    val revisionNumber: Int,
    val predecessorRevisionId: CognitiveId? = null,
    val changeKind: RevisionChangeKind,
    val reason: String,
    val contentFingerprint: String? = null,
    @Serializable(with = InstantIso8601Serializer::class)
    val createdAt: Instant,
    val schemaVersion: Int = 1
) {
    init {
        require(revisionNumber > 0) { "Revision number must be positive" }
        require((revisionNumber == 1) == (predecessorRevisionId == null)) {
            "The first revision has no predecessor; every later revision must identify one"
        }
        require(predecessorRevisionId != id) { "A revision cannot precede itself" }
        require(reason.isNotBlank()) { "Revision reason must not be blank" }
        require(contentFingerprint == null || contentFingerprint.isNotBlank()) {
            "Content fingerprint must not be blank when present"
        }
        require(schemaVersion > 0) { "Schema version must be positive" }
        require(revisionNumber != 1 || changeKind == RevisionChangeKind.CREATED) {
            "The first revision must be marked CREATED"
        }
        require(revisionNumber == 1 || changeKind != RevisionChangeKind.CREATED) {
            "Only the first revision can be marked CREATED"
        }
    }
}

@Serializable
public enum class CompetencyApprovalStatus {
    DRAFT,
    UNDER_REVIEW,
    APPROVED,
    REVOKED
}

@Serializable
public enum class CompetencyTestOutcome {
    NOT_RUN,
    PASSED,
    FAILED,
    INCONCLUSIVE
}

@Serializable
public data class CompetencyValidationTest(
    val name: String,
    val description: String,
    val expectedResult: String,
    val outcome: CompetencyTestOutcome = CompetencyTestOutcome.NOT_RUN,
    @Serializable(with = InstantIso8601Serializer::class)
    val lastRunAt: Instant? = null,
    val evidenceIds: List<CognitiveId> = emptyList()
) {
    init {
        require(name.isNotBlank() && description.isNotBlank() && expectedResult.isNotBlank()) {
            "A competency test requires a name, description and expected result"
        }
        require(evidenceIds.distinct().size == evidenceIds.size) {
            "Competency test evidence references must be unique"
        }
        require(outcome == CompetencyTestOutcome.NOT_RUN || lastRunAt != null) {
            "An executed competency test must record when it was run"
        }
    }
}

/** A versioned method or capability, not an automatic authorization to execute it. */
@Serializable
public data class CognitiveCompetency(
    val id: CognitiveId = CognitiveId.generate(),
    val name: String,
    val domain: String,
    val description: String,
    val method: String,
    val preconditions: List<String>,
    val requiredResources: List<String>,
    val risks: List<String>,
    val validationTests: List<CompetencyValidationTest>,
    val approvalStatus: CompetencyApprovalStatus = CompetencyApprovalStatus.DRAFT,
    val schemaVersion: Int = 1,
    override val revision: Int = 1,
    @Serializable(with = InstantIso8601Serializer::class)
    val createdAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class)
    val reviewedAt: Instant? = null,
    val conceptIds: List<CognitiveId> = emptyList()
) : CognitiveRevisioned {
    init {
        require(name.isNotBlank() && domain.isNotBlank() && description.isNotBlank() && method.isNotBlank()) {
            "A competency requires a name, domain, description and method"
        }
        require(preconditions.none { it.isBlank() } &&
            requiredResources.none { it.isBlank() } &&
            risks.none { it.isBlank() }) {
            "Competency lists cannot contain blank entries"
        }
        require(validationTests.isNotEmpty()) { "A competency requires at least one validation test" }
        require(conceptIds.distinct().size == conceptIds.size) {
            "A competency cannot link the same concept more than once"
        }
        require(schemaVersion > 0 && revision > 0) { "Competency versions must be positive" }
        require(approvalStatus == CompetencyApprovalStatus.DRAFT || reviewedAt != null) {
            "A competency outside DRAFT status must record its review time"
        }
        require(
            approvalStatus != CompetencyApprovalStatus.APPROVED ||
                (validationTests.none { it.outcome == CompetencyTestOutcome.FAILED } &&
                    validationTests.any { it.outcome == CompetencyTestOutcome.PASSED })
        ) {
            "An approved competency requires at least one passed test and no failed tests"
        }
    }
}

@Serializable
public data class ObjectiveCriterion(
    val name: String,
    val description: String,
    val isMandatory: Boolean = true
) {
    init {
        require(name.isNotBlank() && description.isNotBlank()) {
            "An objective criterion requires a name and description"
        }
    }
}

@Serializable
public enum class ObjectiveStatus {
    PROPOSED,
    ACTIVE,
    ACHIEVED,
    NOT_ACHIEVED,
    CANCELLED,
    SUPERSEDED
}

/** A desired result and its explicit, reviewable success conditions. */
@Serializable
public data class CognitiveObjective(
    val id: CognitiveId = CognitiveId.generate(),
    val statement: String,
    val domain: String,
    val successCriteria: List<ObjectiveCriterion>,
    val status: ObjectiveStatus = ObjectiveStatus.PROPOSED,
    @Serializable(with = InstantIso8601Serializer::class)
    val createdAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class)
    val reviewedAt: Instant? = null,
    val schemaVersion: Int = 1,
    override val revision: Int = 1
) : CognitiveRevisioned {
    init {
        require(statement.isNotBlank() && domain.isNotBlank()) {
            "An objective requires a statement and domain"
        }
        require(successCriteria.isNotEmpty()) { "An objective requires success criteria" }
        require(schemaVersion > 0 && revision > 0) { "Objective versions must be positive" }
        require(status == ObjectiveStatus.PROPOSED || reviewedAt != null) {
            "A reviewed objective status must record its review time"
        }
    }
}

@Serializable
public enum class IntentionStatus {
    PENDING,
    ACTIVE,
    COMPLETED,
    CANCELLED,
    SUPERSEDED
}

/**
 * A prospective record only. It does not create a timer, job, notification,
 * background worker or implicit execution request.
 */
@Serializable
public data class CognitiveIntention(
    val id: CognitiveId = CognitiveId.generate(),
    val objectiveId: CognitiveId? = null,
    val intendedAction: String,
    val context: String? = null,
    val status: IntentionStatus = IntentionStatus.PENDING,
    @Serializable(with = InstantIso8601Serializer::class)
    val createdAt: Instant,
    @Serializable(with = InstantIso8601Serializer::class)
    val reviewedAt: Instant? = null,
    val schemaVersion: Int = 1,
    override val revision: Int = 1
) : CognitiveRevisioned {
    init {
        require(intendedAction.isNotBlank()) { "Intended action must not be blank" }
        require(context == null || context.isNotBlank()) { "Intention context must not be blank when present" }
        require(schemaVersion > 0 && revision > 0) { "Intention versions must be positive" }
        require(status == IntentionStatus.PENDING || reviewedAt != null) {
            "A non-pending intention status must record its review time"
        }
    }
}
