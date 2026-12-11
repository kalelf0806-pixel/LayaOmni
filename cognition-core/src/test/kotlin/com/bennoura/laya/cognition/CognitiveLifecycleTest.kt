package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class CognitiveLifecycleTest {
    private val subjectId = CognitiveId.generate()
    private val previousRevisionId = CognitiveId.generate()

    @Test
    fun firstRevisionMustBeCreatedAndHaveNoPredecessor() {
        val first = CognitiveRevision(
            subjectId = subjectId,
            revisionNumber = 1,
            changeKind = RevisionChangeKind.CREATED,
            reason = "Initial validated record",
            createdAt = Instant.parse("2026-12-11T00:00:00Z")
        )
        assertNull(first.predecessorRevisionId)
        assertEquals(1, first.revisionNumber)

        assertFailsWith<IllegalArgumentException> {
            CognitiveRevision(
                subjectId = subjectId,
                revisionNumber = 1,
                predecessorRevisionId = previousRevisionId,
                changeKind = RevisionChangeKind.CREATED,
                reason = "Invalid first revision",
                createdAt = Instant.parse("2026-12-11T00:00:00Z")
            )
        }
    }

    @Test
    fun laterRevisionMustLinkToItsPredecessorWithoutOverwritingIt() {
        val next = CognitiveRevision(
            subjectId = subjectId,
            revisionNumber = 2,
            predecessorRevisionId = previousRevisionId,
            changeKind = RevisionChangeKind.CORRECTED,
            reason = "Correction supported by new evidence",
            contentFingerprint = "sha256:example",
            createdAt = Instant.parse("2026-12-11T00:00:00Z")
        )
        assertEquals(previousRevisionId, next.predecessorRevisionId)

        assertFailsWith<IllegalArgumentException> {
            CognitiveRevision(
                subjectId = subjectId,
                revisionNumber = 2,
                changeKind = RevisionChangeKind.UPDATED,
                reason = "Missing predecessor",
                createdAt = Instant.parse("2026-12-11T00:00:00Z")
            )
        }
    }

    @Test
    fun competencyRequiresTestsAndReviewTimestampWhenApproved() {
        val test = CompetencyValidationTest(
            name = "Synthetic validation",
            description = "Run against a deterministic synthetic input",
            expectedResult = "Expected output is reproduced"
        )
        val draft = CognitiveCompetency(
            name = "Unit conversion",
            domain = "Measurement",
            description = "Convert compatible physical units",
            method = "Use dimensionally consistent conversion factors",
            preconditions = listOf("Input unit is known"),
            requiredResources = listOf("Unit definitions"),
            risks = listOf("Incorrect or ambiguous unit"),
            validationTests = listOf(test),
            createdAt = Instant.parse("2026-12-11T00:00:00Z")
        )
        assertEquals(CompetencyApprovalStatus.DRAFT, draft.approvalStatus)

        assertFailsWith<IllegalArgumentException> {
            CognitiveCompetency(
                name = "Incomplete",
                domain = "Measurement",
                description = "Missing tests",
                method = "Method",
                preconditions = emptyList(),
                requiredResources = emptyList(),
                risks = emptyList(),
                validationTests = emptyList(),
                createdAt = Instant.parse("2026-12-11T00:00:00Z")
            )
        }
        assertFailsWith<IllegalArgumentException> {
            draft.copy(
                approvalStatus = CompetencyApprovalStatus.APPROVED,
                reviewedAt = Instant.EPOCH
            )
        }
        assertFailsWith<IllegalArgumentException> {
            draft.copy(
                validationTests = listOf(
                    test.copy(outcome = CompetencyTestOutcome.FAILED, lastRunAt = Instant.EPOCH)
                ),
                approvalStatus = CompetencyApprovalStatus.APPROVED,
                reviewedAt = Instant.EPOCH
            )
        }
        assertFailsWith<IllegalArgumentException> {
            draft.copy(
                validationTests = listOf(test.copy(outcome = CompetencyTestOutcome.NOT_RUN, lastRunAt = null)),
                approvalStatus = CompetencyApprovalStatus.APPROVED,
                reviewedAt = Instant.EPOCH
            )
        }
        val passedTest = test.copy(
            outcome = CompetencyTestOutcome.PASSED,
            lastRunAt = Instant.EPOCH
        )
        val approved = draft.copy(
            validationTests = listOf(passedTest),
            approvalStatus = CompetencyApprovalStatus.APPROVED,
            reviewedAt = Instant.EPOCH
        )
        assertEquals(CompetencyApprovalStatus.APPROVED, approved.approvalStatus)
        assertEquals(CompetencyTestOutcome.PASSED, approved.validationTests.single().outcome)
    }

    @Test
    fun executedCompetencyTestMustRecordTime() {
        assertFailsWith<IllegalArgumentException> {
            CompetencyValidationTest(
                name = "Test",
                description = "Description",
                expectedResult = "Pass",
                outcome = CompetencyTestOutcome.PASSED
            )
        }
        val passed = CompetencyValidationTest(
            name = "Test",
            description = "Description",
            expectedResult = "Pass",
            outcome = CompetencyTestOutcome.PASSED,
            lastRunAt = Instant.EPOCH
        )
        assertEquals(CompetencyTestOutcome.PASSED, passed.outcome)
    }

    @Test
    fun objectiveRequiresExplicitSuccessCriteria() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveObjective(
                statement = "Improve retrieval",
                domain = "Memory",
                successCriteria = emptyList(),
                createdAt = Instant.parse("2026-12-11T00:00:00Z")
            )
        }
        val objective = CognitiveObjective(
            statement = "Retrieve a supported fact",
            domain = "Knowledge",
            successCriteria = listOf(
                ObjectiveCriterion("Traceability", "Every result identifies its evidence")
            ),
            createdAt = Instant.parse("2026-12-11T00:00:00Z")
        )
        assertEquals(ObjectiveStatus.PROPOSED, objective.status)
    }

    @Test
    fun intentionIsOnlyProspectiveAndDoesNotRequireSchedule() {
        val intention = CognitiveIntention(
            objectiveId = subjectId,
            intendedAction = "Review the candidate knowledge during the next user session",
            createdAt = Instant.parse("2026-12-11T00:00:00Z")
        )
        assertEquals(IntentionStatus.PENDING, intention.status)
        assertNull(intention.reviewedAt)
    }

    @Test
    fun nonPendingIntentionRequiresReviewTimestamp() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveIntention(
                intendedAction = "Perform an explicit review",
                status = IntentionStatus.ACTIVE,
                createdAt = Instant.parse("2026-12-11T00:00:00Z")
            )
        }
    }
}
