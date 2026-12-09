package com.bennoura.laya.core.ai

import com.bennoura.laya.core.db.SkillDao
import com.bennoura.laya.core.storage.StorageGuard
import com.bennoura.laya.skills.core.SkillStagingStore
import com.bennoura.laya.skills.core.isSkillApprovedForExecution
import org.json.JSONObject

/**
 * Gemma Decision — Passe 1 sémantique en mode LOCAL_ONLY (architecture
 * en 2 passes, comme Gemini Decision).
 *
 * Passe 1 (décision légère) : Gemma 4 local est interrogé avec le prompt
 * de routage externalisé (`System/prompts/router_local.md`, modifiable à
 * chaud, zéro prompt en dur) + la liste dynamique des compétences
 * APPROVED (nom + description). Il renvoie un mini-JSON très court :
 * intention exacte (`skillId` + `cleanArg` extrait en langage naturel,
 * `needsMemory`, ou réponse directe). Le moteur déjà chargé en RAM est
 * réutilisé (même signature, pas de rechargement) ; la conversation est
 * neuve à chaque décision (aucun contexte conservé).
 *
 * Passe 2 (exécution) : faite par l'appelant — si un skill APPROVED est
 * sélectionné, il est exécuté avec `cleanArg` ; sinon la génération
 * complète repart avec Gemma 4 local sur le moteur déjà chargé.
 *
 * Aucun mot-clé, aucune regex d'intention : tout est compris par le sens
 * de la phrase. Un `skillId` renvoyé par le modèle mais absent de la
 * liste APPROVED est ignoré (retour à TEXT_CHAT).
 */
class LocalGemmaDecision(
    private val localGemma: LocalGemmaEngine,
    private var skillDao: SkillDao,
    private val storageGuard: StorageGuard?
) {
    /**
     * Bascule Room : quand la base passe de la RAM au disque, la
     * décision locale pointe son skillDao vers la nouvelle base sans
     * être reconstruite.
     */
    fun rebindSkillDao(dao: SkillDao) { skillDao = dao }

    suspend fun decide(query: String, hasMedia: Boolean): SemanticDecision {
        // Avec des pièces jointes, on ne dispatche pas de skill : le
        // modèle analyse directement les fichiers (même règle que cloud).
        if (hasMedia) return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE")

        val staging = storageGuard?.let { SkillStagingStore(it) }
        val approved = runCatching { skillDao.getAllSnapshot() }
            .getOrDefault(emptyList())
            .filter { it.isNative || it.isDynamic }
            .filter { isSkillApprovedForExecution(it, staging) }
            .take(26)
        val allowedIds = approved.map { it.id }.toSet()

        // Lecture stricte : sans prompt (ni fichier ni asset
        // lisibles), pas de décision locale — on retombe sur TEXT_CHAT.
        val basePrompt = storageGuard?.readRouterLocalPrompt()?.takeIf { it.isNotBlank() }
            ?: return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE")
        val skillsBlock = if (approved.isEmpty()) "(aucune compétence disponible)"
        else approved.joinToString("\n") { "- ${it.id} : ${it.name} — ${it.description.take(160)}" }
        val prompt = "$basePrompt\n\n## Compétences disponibles\n$skillsBlock\n\nDemande : $query\nJSON :"

        val raw = localGemma.generate("", prompt, keepConversation = false)
            .getOrNull()?.text.orEmpty()
        return parseDecision(raw, allowedIds)
    }

    private fun parseDecision(raw: String, allowedSkillIds: Set<String>): SemanticDecision {
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE")
        val obj = runCatching { JSONObject(raw.substring(s, e + 1)) }.getOrNull()
            ?: return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE")
        val intent = obj.optString("intent", "TEXT_CHAT").uppercase().trim()
        val needsMemory = obj.optBoolean("needsMemory", false)
        val shouldSaveMemory = obj.optBoolean("shouldSaveMemory", false)
        val skillId = obj.optString("skillId", "").trim()
        val cleanArg = obj.optString("cleanArg", "").trim().ifBlank { null }
        val imageCount = obj.optInt("imageCount", 1).coerceIn(1, 20)
        // Style visuel décidé par le sens (Passe 1 locale) — aucun mot
        // en dur ne lit la demande dans le code.
        val visualStyle = VisualStyle.fromModelValue(obj.optString("visualStyle", "").takeIf { it.isNotBlank() })
        return when (intent) {
            "IMAGE_GEN" -> SemanticDecision(ModelNature.IMAGE_GEN, "SIMPLE", cleanArg = cleanArg, imageCount = imageCount, needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory, visualStyle = visualStyle)
            "VIDEO_GEN" -> SemanticDecision(ModelNature.VIDEO_GEN, "SIMPLE", skillId = "__VIDEO_GEN__", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory, visualStyle = visualStyle)
            "TTS_AUDIO" -> SemanticDecision(ModelNature.TTS_AUDIO, "SIMPLE", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
            "CREATE_TOOL" -> SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__CREATE_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
            "MODIFY_TOOL" -> SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__MODIFY_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
            "CLARIFY_NEEDED" -> SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", needsClarification = true, needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
            "SKILL" -> {
                if (skillId.isNotBlank() && skillId in allowedSkillIds) {
                    SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = skillId, cleanArg = cleanArg, needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
                } else {
                    SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
                }
            }
            else -> SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
        }
    }
}
