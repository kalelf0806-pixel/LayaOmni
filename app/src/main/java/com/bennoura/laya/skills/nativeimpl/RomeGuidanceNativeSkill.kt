package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.core.cognition.CognitiveKnowledgeBridge
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Read-only documentary lookup over the local ROME and Lexique references. */
class RomeGuidanceNativeSkill(
    private val knowledge: CognitiveKnowledgeBridge
) : NativeSkill {
    override val id: String = "rome_guidance"

    @Volatile
    var lastLoadError: String? = null
        private set

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = executeQuery(input)

    /** Query entry point kept independent of Android app services for deterministic tests. */
    suspend fun executeQuery(input: String): SkillResult = withContext(Dispatchers.IO) {
        if (input.isBlank()) return@withContext SkillResult.Error("Précise le métier, la compétence ou l'objectif à documenter.")
        var resolver = knowledge.knowledgeResolver()
        if (resolver == null) {
            knowledge.ensureLoaded()
            resolver = knowledge.knowledgeResolver()
        }
        if (resolver == null) {
            lastLoadError = knowledge.lastLoadError ?: "Cause de chargement des bases Lexique/ROME inconnue."
            return@withContext SkillResult.Markdown(
                "Guidage ROME indisponible",
                "Chargement des bases Lexique/ROME impossible : $lastLoadError Aucune action n'a été exécutée."
            )
        }
        lastLoadError = null
        val loadedResolver = resolver ?: return@withContext SkillResult.Error("Résolveur ROME indisponible après rechargement.")
        runCatching {
            val result = loadedResolver.resolve(input, emptySet(), Instant.now())
            val plan = result.plan
            buildString {
                append("# Référentiel ROME + Lexique — guidage documentaire\n\n")
                append("**Objectif :** ").append(plan.goalSummary).append("\n\n")
                append("**État : GUIDANCE_ONLY_UNAPPROVED** — aucune exécution physique autorisée.\n")
                append("Compétences : **DRAFT** ; tests : **NOT_RUN**.\n\n")
                if (result.occupations.isNotEmpty()) {
                    append("## Métiers ROME\n")
                    result.occupations.forEach { occupation ->
                        append("- **").append(occupation.romeCode).append("** — ")
                        append(occupation.concept.labels["fr"] ?: occupation.romeCode).append("\n")
                        occupation.competencies.forEach { competency ->
                            append("  - ").append(competency.name)
                                .append(" [").append(competency.approvalStatus.name)
                                .append(" / ").append(competency.validationTests.joinToString { it.outcome.name }).append("]\n")
                        }
                    }
                    append("\n")
                }
                if (plan.steps.isNotEmpty()) {
                    append("## Étapes documentaires ordonnées\n")
                    plan.steps.forEach { step ->
                        append(step.order).append(". **").append(step.title).append("** — ")
                            .append(step.description)
                        if (step.preconditions.isNotEmpty()) append(" (Prérequis : ")
                            .append(step.preconditions.joinToString("; ")).append(")")
                        append("\n")
                    }
                    append("\n")
                }
                if (plan.requiredToolsAndResources.isNotEmpty()) {
                    append("## Ressources et outils requis\n")
                    plan.requiredToolsAndResources.forEach { append("- ").append(it).append("\n") }
                    append("\n")
                }
                if (plan.requiredKnowledge.isNotEmpty()) {
                    append("## Savoirs théoriques\n")
                    plan.requiredKnowledge.forEach { append("- ").append(it).append("\n") }
                    append("\n")
                }
                if (plan.spatialAndQuantitativeConstraints.isNotEmpty()) {
                    append("## Primitives spatiales et quantitatives\n")
                    plan.spatialAndQuantitativeConstraints.forEach { append("- ").append(it).append("\n") }
                    append("\n")
                }
                append("## Risques et précautions\n")
                plan.safetyRisksAndPrecautions.forEach { append("- ").append(it).append("\n") }
                append("\n**GUIDANCE_ONLY_UNAPPROVED — DRAFT / NOT_RUN — AUCUNE EXÉCUTION PHYSIQUE AUTORISÉE.**")
            }
        }.fold(
            onSuccess = { SkillResult.Markdown("Guidage ROME — documentaire uniquement", it) },
            onFailure = { SkillResult.Error("Consultation ROME/Lexique impossible : ${it.message ?: "erreur inconnue"}") }
        )
    }
}
