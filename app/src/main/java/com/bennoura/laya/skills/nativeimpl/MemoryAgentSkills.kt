package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.core.agent.MemoryAgent
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import org.json.JSONObject

/**
 * Primitives de mémoire auto-éditable (style Letta / MemGPT), exposées
 * au cerveau comme des skills natifs routables par la Passe 1 :
 * - `memory_save` : enregistre un fait durable (domaine, entités,
 *   contenu extraits du sens de la phrase) ;
 * - `memory_update` : met à jour le contenu d'une trace obsolète ;
 * - `memory_consolidate` : compacte la mémoire quand le contexte
 *   approche de sa limite (archive + résumé, jamais de suppression
 *   silencieuse — le journal garde chaque archivage).
 *
 * L'identification de la trace et du nouveau contenu est faite par le
 * SENS de la demande (appel JSON léger au modèle, comme la détection
 * de profil du Codeur Polyglotte), jamais par des mots-clés en dur.
 * Pour `memory_update`, le modèle choisit le `rowId` dans la liste
 * réelle des 30 dernières traces — il ne devine plus un numéro.
 * Toute mise à jour est journalisée par [MemoryAgent] / le coffre.
 */
class MemoryUpdateNativeSkill(private val memoryAgent: MemoryAgent) : NativeSkill {
    override val id = "memory_update"

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val q = input.trim()
        if (q.isBlank()) {
            return SkillResult.Markdown(
                "Mémoire — Mise à jour",
                "Indique en langage naturel quelle trace mettre à jour et par quoi la remplacer (par exemple : la trace sur mon ancien poste, remplace son contenu par le nouveau)."
            )
        }
        // Le modèle choisit le vrai rowId dans la liste réelle des
        // 30 dernières traces (rowId + domaine + contenu) — il ne
        // devine plus un numéro sans rien connaître de la mémoire.
        val traces = ctx.memoryVault?.listAll(30).orEmpty()
        val tracesBlock = if (traces.isEmpty()) ""
        else "\nTraces existantes (rowId — domaine — contenu) :\n" + traces.joinToString("\n") {
            "#${it.rowId} [${it.domaine}] ${it.contenu.take(160)}"
        } + "\nChoisis le rowId de la trace à modifier dans cette liste."
        val prompt = "Identifie la trace mémoire à mettre à jour et son nouveau contenu. JSON strict sur une seule ligne : {\"rowId\": 0, \"newContent\": \"...\"}$tracesBlock\nDemande : ${q.take(800)}"
        val raw = ctx.aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0, allowLocalFallback = true)
            .getOrNull()?.text.orEmpty()
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return SkillResult.Error("Impossible d'identifier la trace à mettre à jour.")
        val obj = runCatching { JSONObject(raw.substring(s, e + 1)) }.getOrNull()
            ?: return SkillResult.Error("Impossible d'identifier la trace à mettre à jour.")
        val rowId = obj.optLong("rowId", 0L)
        val newContent = obj.optString("newContent", "").trim()
        if (rowId <= 0L || newContent.isBlank()) {
            return SkillResult.Error("Trace introuvable ou nouveau contenu vide — précise quelle trace mettre à jour et par quoi.")
        }
        val ok = memoryAgent.memoryUpdate(rowId, newContent)
        return if (ok) SkillResult.Markdown(
            "Mémoire — Mise à jour",
            "Trace $rowId mise à jour (consignée dans `memoire_journal.md`)."
        ) else SkillResult.Error("Échec de la mise à jour de la trace $rowId.")
    }
}

class MemorySaveNativeSkill(private val memoryAgent: MemoryAgent) : NativeSkill {
    override val id = "memory_save"

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val q = input.trim()
        if (q.isBlank()) {
            return SkillResult.Markdown(
                "Mémoire — Enregistrement",
                "Dis-moi en langage naturel ce qu'il faut retenir (par exemple : retiens que je préfère le thé au café, ou que mon nouveau poste est développeur Android)."
            )
        }
        val prompt = "Extrais ce qu'il faut mémoriser de cette demande. JSON strict sur une seule ligne : {\"domaine\": \"...\", \"entites\": \"...\", \"contenu\": \"...\"}\nDemande : ${q.take(800)}"
        val raw = ctx.aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0, allowLocalFallback = true)
            .getOrNull()?.text.orEmpty()
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return SkillResult.Error("Impossible d'extraire ce qu'il faut mémoriser.")
        val obj = runCatching { JSONObject(raw.substring(s, e + 1)) }.getOrNull()
            ?: return SkillResult.Error("Impossible d'extraire ce qu'il faut mémoriser.")
        val domaine = obj.optString("domaine", "").trim().ifBlank { "Général" }
        val entites = obj.optString("entites", "").trim()
        val contenu = obj.optString("contenu", "").trim()
        if (contenu.isBlank()) {
            return SkillResult.Error("Contenu à mémoriser vide — précise ce qu'il faut retenir.")
        }
        val rowId = memoryAgent.memorySave(domaine, entites, contenu)
        return if (rowId != null) SkillResult.Markdown(
            "Mémoire — Enregistrement",
            "Trace $rowId enregistrée [$domaine] (consignée dans `memoire_journal.md`)."
        ) else SkillResult.Error("Échec de l'enregistrement en mémoire.")
    }
}

class MemoryConsolidateNativeSkill(private val memoryAgent: MemoryAgent) : NativeSkill {
    override val id = "memory_consolidate"

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        // Budget : moitié du volume actuel si la demande n'en précise
        // pas — la compaction vise toujours à revenir sous la moitié
        // du volume, jamais une limite arbitraire figée.
        val report = memoryAgent.consolidateWithDefaultBudget()
        return SkillResult.Markdown(
            "Mémoire — Compaction",
            "- Traces archivées : ${report.archivedCount}\n" +
                "- Résumé de synthèse ajouté : ${if (report.summaryAdded) "oui" else "non"}\n" +
                "- Volume : ${report.charsBefore} → ${report.charsAfter} caractères.\n" +
                "Chaque archivage est consigné dans `memoire_journal.md`."
        )
    }
}
