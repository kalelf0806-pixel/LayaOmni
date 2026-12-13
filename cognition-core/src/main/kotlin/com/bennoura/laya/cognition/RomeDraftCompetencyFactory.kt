package com.bennoura.laya.cognition

import java.time.Instant

/**
 * Single safety boundary for competency records derived from external ROME data.
 * The factory never creates an approved competency or a passed validation result.
 */
internal object RomeDraftCompetencyFactory {
    private const val VALIDATION_NAME = "Revue humaine de la compétence ROME"
    private const val VALIDATION_DESCRIPTION =
        "Vérifier la méthode, les préconditions, les ressources et les risques dans le contexte réel avant toute exécution."
    private const val VALIDATION_EXPECTED_RESULT =
        "Validation humaine explicite et vérification indépendante des contraintes de sûreté."

    fun enforceDraft(competency: CognitiveCompetency): CognitiveCompetency =
        competency.copy(
            approvalStatus = CompetencyApprovalStatus.DRAFT,
            reviewedAt = null,
            validationTests = competency.validationTests.map { test ->
                test.copy(outcome = CompetencyTestOutcome.NOT_RUN, lastRunAt = null)
            }
        )

    fun enforceDraft(occupation: RomeImportedOccupation): RomeImportedOccupation =
        occupation.copy(competencies = occupation.competencies.map(::enforceDraft))

    fun create(
        id: CognitiveId,
        name: String,
        domain: String,
        description: String,
        method: String,
        preconditions: List<String>,
        requiredResources: List<String>,
        risks: List<String>,
        createdAt: Instant,
        conceptIds: List<CognitiveId>
    ): CognitiveCompetency = CognitiveCompetency(
        id = id,
        name = name,
        domain = domain,
        description = description,
        method = method,
        preconditions = preconditions.distinct(),
        requiredResources = requiredResources.distinct(),
        risks = risks.distinct(),
        validationTests = listOf(
            CompetencyValidationTest(
                name = VALIDATION_NAME,
                description = VALIDATION_DESCRIPTION,
                expectedResult = VALIDATION_EXPECTED_RESULT,
                outcome = CompetencyTestOutcome.NOT_RUN
            )
        ),
        approvalStatus = CompetencyApprovalStatus.DRAFT,
        createdAt = createdAt,
        conceptIds = conceptIds.distinct()
    )
}
