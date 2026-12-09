package com.bennoura.laya.core.agent

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.storage.StorageGuard
import com.bennoura.laya.skills.core.SkillResult
import org.json.JSONObject

/**
 * Boucle d'observation & auto-correction (inspirée de Claude Code).
 *
 * Quand un skill ou un outil échoue (ou renvoie une erreur technique),
 * le cerveau :
 * 1. observe l'erreur (consignée dans le bus d'événements),
 * 2. demande au modèle une correction — nouvel argument propre ou
 *    autre outil APPROVED — via le prompt externalisé
 *    (`System/prompts/agent_correction.md`, modifiable à chaud),
 * 3. réessaie avec l'argument corrigé (ou l'outil de remplacement),
 * 4. abandonne proprement après le budget d'essais, en rapportant la
 *    dernière erreur au lieu d'inventer un résultat.
 *
 * Le budget d'essais est DYNAMIQUE, borné par la capacité matérielle :
 * il est fourni par l'appelant à partir de [com.bennoura.laya.core.hardware.DynamicCapacity]
 * (RAM libre, niveau thermique) — jamais un nombre arbitraire figé :
 * un téléphone chaud ou à court de RAM n'obtient qu'un seul essai
 * supplémentaire, un téléphone frais davantage. Aucune boucle infinie :
 * chaque tentative est comptée et le budget est strict.
 */
class SelfCorrectionLoop(
    private val aiRouter: UnifiedAiRouter,
    private val eventStream: CognitiveEventStream,
    private val storageGuard: StorageGuard? = null,
    /** Budget d'essais supplémentaires, calculé depuis la capacité matérielle. */
    private val retryBudget: () -> Int = { 1 }
) {

    data class ExecutionOutcome(
        val result: SkillResult,
        val attempts: Int,
        val corrected: Boolean
    )

    /**
     * Exécute un skill avec auto-correction.
     *
     * @param skillId outil choisi par la Passe 1.
     * @param input argument propre (cleanArg) de la Passe 1.
     * @param execute exécution réelle (registre de skills de l'appelant).
     * @param approvedAlternates autres outils APPROVED proposables en
     *        remplacement (ids) — jamais un outil en staging.
     */
    suspend fun executeSkill(
        skillId: String,
        input: String,
        execute: suspend (String, String) -> SkillResult,
        approvedAlternates: List<String> = emptyList()
    ): ExecutionOutcome {
        val budget = retryBudget().coerceIn(0, MAX_RETRIES)
        var currentId = skillId
        var currentInput = input
        var attempts = 0
        var corrected = false
        var lastError: SkillResult.Error? = null

        while (true) {
            attempts++
            val step = eventStream.beginStep(
                CognitivePhase.ACTION,
                "Skill $currentId",
                "Tentative $attempts"
            )
            val result = runCatching { execute(currentId, currentInput) }
                .getOrElse { SkillResult.Error(it.message ?: "Erreur d'exécution") }
            when (result) {
                is SkillResult.Error -> {
                    lastError = result
                    eventStream.failStep(step, result.message)
                    eventStream.record(
                        CognitivePhase.OBSERVATION, "skill_error",
                        "Échec $currentId (tentative $attempts)",
                        result.message.take(400)
                    )
                    if (attempts > budget) break
                    val correction = suggestCorrection(currentId, currentInput, result.message, approvedAlternates)
                    if (correction == null) break
                    corrected = true
                    eventStream.record(
                        CognitivePhase.CORRECTION, "retry_plan",
                        "Correction proposée pour $currentId",
                        correction.describe()
                    )
                    currentId = correction.skillId ?: currentId
                    currentInput = correction.adjustedArg ?: currentInput
                }
                else -> {
                    eventStream.finishStep(step)
                    eventStream.record(
                        CognitivePhase.OBSERVATION, "skill_success",
                        "Réussite $currentId (tentative $attempts)",
                        ""
                    )
                    return ExecutionOutcome(result, attempts, corrected)
                }
            }
        }
        return ExecutionOutcome(
            lastError ?: SkillResult.Error("Échec sans détail"),
            attempts,
            corrected
        )
    }

    private data class Correction(
        val skillId: String?,
        val adjustedArg: String?
    ) {
        fun describe(): String = buildString {
            if (skillId != null) append("outil de remplacement : $skillId. ")
            if (adjustedArg != null) append("argument ajusté : ${adjustedArg.take(120)}")
        }.ifBlank { "aucun ajustement" }
    }

    /** Demande au modèle comment corriger : nouvel argument propre ou
     *  autre outil APPROVED. Le prompt est externalisé ; la réponse est
     *  un JSON strict. Toute proposition hors liste APPROVED est ignorée. */
    private suspend fun suggestCorrection(
        skillId: String,
        input: String,
        error: String,
        approvedAlternates: List<String>
    ): Correction? {
        // Lecture stricte : sans prompt externalisé lisible, pas de
        // correction proposée (jamais de prompt en dur ici).
        val promptTemplate = storageGuard?.readAgentCorrectionPrompt()?.takeIf { it.isNotBlank() } ?: return null
        val alternatesBlock = if (approvedAlternates.isEmpty()) {
            "Aucun outil de remplacement disponible."
        } else {
            "Outils APPROVED remplaçants possibles : ${approvedAlternates.joinToString(", ")}."
        }
        val prompt = "$promptTemplate\n\nOutil : $skillId\nArgument : ${input.take(1000)}\nErreur observée : ${error.take(500)}\n$alternatesBlock\nJSON :"
        val raw = aiRouter.generate(
            prompt,
            mode = AiMode.FAST_ECONOMY,
            jsonOutput = true,
            temperature = 0.0,
            allowLocalFallback = true
        ).getOrNull()?.text.orEmpty()
        if (raw.isBlank()) return null
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        val obj = runCatching { JSONObject(raw.substring(s, e + 1)) }.getOrNull() ?: return null
        val adjustedArg = obj.optString("adjustedArg", "").trim().takeIf { it.isNotBlank() && it != input }
        val alternate = obj.optString("alternateSkillId", "").trim()
            .takeIf { it.isNotBlank() && it != skillId && it in approvedAlternates }
        if (adjustedArg == null && alternate == null) return null
        return Correction(skillId = alternate, adjustedArg = adjustedArg)
    }

    companion object {
        /** Plafond absolu d'essais supplémentaires, quelle que soit la
         *  capacité : la boucle ne peut jamais tourner sans fin. */
        const val MAX_RETRIES = 3
    }
}
