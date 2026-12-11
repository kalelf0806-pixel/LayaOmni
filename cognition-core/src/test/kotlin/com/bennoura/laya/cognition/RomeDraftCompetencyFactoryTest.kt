package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RomeDraftCompetencyFactoryTest {
    private val createdAt = Instant.parse("2026-12-11T12:00:00Z")

    @Test
    fun factoryCreatesDraftsAndReassertsDraftStateForExternallyModifiedRecords() {
        val conceptId = CognitiveId.parse("00000000-0000-0000-0000-000000000001")
        val competency = RomeDraftCompetencyFactory.create(
            id = CognitiveId.parse("00000000-0000-0000-0000-000000000002"),
            name = "Diagnostiquer une panne",
            domain = "ROME:I1604",
            description = "Identifier les causes possibles d'une défaillance.",
            method = "Contrôler les systèmes concernés.",
            preconditions = listOf("Véhicule immobilisé", "Véhicule immobilisé"),
            requiredResources = listOf("Pont élévateur"),
            risks = listOf("Écrasement"),
            createdAt = createdAt,
            conceptIds = listOf(conceptId, conceptId)
        )

        assertEquals(CompetencyApprovalStatus.DRAFT, competency.approvalStatus)
        assertEquals(listOf(CompetencyTestOutcome.NOT_RUN), competency.validationTests.map { it.outcome })
        assertEquals(listOf("Véhicule immobilisé"), competency.preconditions)
        assertEquals(listOf(conceptId), competency.conceptIds)

        val externallyApproved = competency.copy(
            approvalStatus = CompetencyApprovalStatus.APPROVED,
            reviewedAt = createdAt,
            validationTests = competency.validationTests.map {
                it.copy(outcome = CompetencyTestOutcome.PASSED, lastRunAt = createdAt)
            }
        )
        val enforced = RomeDraftCompetencyFactory.enforceDraft(externallyApproved)

        assertEquals(CompetencyApprovalStatus.DRAFT, enforced.approvalStatus)
        assertNull(enforced.reviewedAt)
        assertEquals(listOf(CompetencyTestOutcome.NOT_RUN), enforced.validationTests.map { it.outcome })
        assertEquals(listOf(null), enforced.validationTests.map { it.lastRunAt })
    }

    @Test
    fun occupationBoundaryReassertsDraftStateForEveryCompetency() {
        val concept = CognitiveConcept(
            labels = mapOf("fr" to "Mécanique automobile"),
            definitions = mapOf("fr" to "Entretien et réparation de véhicules.")
        )
        val first = RomeDraftCompetencyFactory.create(
            id = CognitiveId.parse("00000000-0000-0000-0000-000000000003"),
            name = "Diagnostiquer",
            domain = "ROME:I1604",
            description = "Identifier une panne.",
            method = "Effectuer des contrôles.",
            preconditions = emptyList(),
            requiredResources = emptyList(),
            risks = emptyList(),
            createdAt = createdAt,
            conceptIds = listOf(concept.id)
        )
        val reviewedAt = Instant.parse("2026-12-11T12:00:00Z")
        val approved = first.copy(
            approvalStatus = CompetencyApprovalStatus.APPROVED,
            validationTests = first.validationTests.map {
                it.copy(outcome = CompetencyTestOutcome.PASSED, lastRunAt = reviewedAt)
            },
            reviewedAt = reviewedAt
        )
        val occupation = RomeImportedOccupation("I1604", concept, listOf(approved))
        val safeOccupation = RomeDraftCompetencyFactory.enforceDraft(occupation)

        assertTrue(safeOccupation.competencies.all { it.approvalStatus == CompetencyApprovalStatus.DRAFT })
        assertTrue(safeOccupation.competencies.all {
            it.validationTests.all { test -> test.outcome == CompetencyTestOutcome.NOT_RUN }
        })
    }
}
