package com.bennoura.laya.core.agent

import com.bennoura.laya.skills.core.DynamicSkillFactory

/**
 * Capitalisation des réussites (inspirée de Voyager).
 *
 * Quand un enchaînement multi-étapes réussit sur une demande complexe
 * et nouvelle, le cerveau propose de le sauvegarder comme nouvelle
 * compétence candidate : la proposition apparaît dans le cockpit, et
 * SEULE l'approbation explicite de l'utilisateur la dépose dans
 * `Sandbox/Staging/` via [DynamicSkillFactory] — exactement comme
 * toute compétence générée (validation technique, manifeste JSON,
 * statut STAGED, jamais d'activation automatique).
 *
 * Rien n'est jamais activé ici : [propose] ne fait que préparer un
 * candidat, [approve] le forge en staging, [dismiss] l'oublie.
 */
data class CapitalizationCandidate(
    val id: String,
    val title: String,
    val description: String,
    val steps: List<String>,
    val sourceQuery: String,
    val specPrompt: String
)

class SuccessCapitalizer(
    private val eventStream: CognitiveEventStream,
    private val dynamicFactory: DynamicSkillFactory
) {
    private val pending = LinkedHashMap<String, CapitalizationCandidate>()

    /** Prépare un candidat à partir d'un enchaînement réussi.
     *  Retourne null si l'enchaînement est trop court pour valoir une
     *  compétence (une seule étape ne capitalise rien). */
    fun propose(sourceQuery: String, steps: List<String>): CapitalizationCandidate? {
        if (steps.size < 2) return null
        val key = steps.joinToString(" > ")
        if (pending.values.any { it.steps.joinToString(" > ") == key }) return null
        val candidate = CapitalizationCandidate(
            id = "cap_${System.currentTimeMillis() / 1000}",
            title = steps.first().take(60),
            description = "Enchaînement réussi en ${steps.size} étapes : ${steps.joinToString(" → ")}",
            steps = steps,
            sourceQuery = sourceQuery,
            specPrompt = buildString {
                append("Crée une compétence réutilisable qui reproduit cet enchaînement réussi.\n")
                append("Demande d'origine : $sourceQuery\n")
                append("Étapes réussies, dans l'ordre :\n")
                steps.forEachIndexed { i, s -> append("${i + 1}. $s\n") }
                append("La compétence doit accepter une demande en langage naturel du même type et reproduire ces étapes.")
            }
        )
        pending[candidate.id] = candidate
        eventStream.record(
            CognitivePhase.CAPITALIZATION, "candidate_proposed",
            "Réussite capitalisable proposée : ${candidate.title}",
            candidate.description
        )
        return candidate
    }

    fun candidates(): List<CapitalizationCandidate> = pending.values.toList()

    fun dismiss(id: String): Boolean = pending.remove(id) != null

    /** Approbation explicite : forge la compétence EN STAGING
     *  (validation + manifeste, activation seulement après approbation
     *  dans l'écran Assistant, comme toute compétence générée). */
    suspend fun approve(id: String): Result<String> {
        val candidate = pending[id] ?: return Result.failure(IllegalStateException("Candidat introuvable."))
        return dynamicFactory.createSkillFromIntent(candidate.specPrompt)
            .onSuccess {
                pending.remove(id)
                eventStream.record(
                    CognitivePhase.CAPITALIZATION, "candidate_approved",
                    "Candidat forgé en staging : ${it.name}",
                    "id ${it.id}"
                )
            }.map { it.id }
    }
}
