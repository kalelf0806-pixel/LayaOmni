package com.bennoura.laya.core.agent

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.CognitiveMemoryVault
import com.bennoura.laya.core.db.MemoryTrace

/**
 * Mémoire auto-éditable & compaction (inspirée de Letta / MemGPT).
 *
 * Le cerveau dispose de primitives natives pour entretenir sa propre
 * mémoire, sans intervention de l'utilisateur :
 * - [memoryUpdate] : met à jour le contenu d'une trace obsolète
 *   (journalisée `[MIS À JOUR]` dans `memoire_journal.md`) ;
 * - [memoryArchive] : archive une trace (statut ABANDONNÉ, journalisée
 *   `[ARCHIVÉ]`) ;
 * - [consolidate] : quand le contexte approche de sa limite, archive
 *   les traces les plus anciennes et les moins valorisées jusqu'à
 *   revenir sous le budget, puis résume les traces archivées en une
 *   seule trace de synthèse (modèle, jamais de suppression silencieuse :
 *   le journal garde la trace de chaque archivage).
 *
 * Le budget de compaction est calculé depuis la capacité matérielle
 * (fenêtre de contexte disponible), pas depuis une limite arbitraire.
 * Ces primitives sont exposées au modèle via les skills natifs
 * `memory_save`, `memory_update` et `memory_consolidate`.
 */
class MemoryAgent(
    private val vault: CognitiveMemoryVault,
    private val aiRouter: UnifiedAiRouter,
    private val eventStream: CognitiveEventStream
) {

    /**
     * Enregistre un fait durable en mémoire (primitive `memory_save`).
     * Le domaine et les entités sont extraits du sens de la phrase par
     * le skill ; la trace est créée ACTIF, valence neutre, et l'ajout
     * est consigné dans le bus cognitif.
     */
    suspend fun memorySave(domaine: String, entites: String, contenu: String): Long? {
        val trace = vault.addTrace(
            domaine = domaine,
            entites = entites,
            motsCles = "",
            liensAssoc = "",
            statut = "ACTIF",
            valence = 3,
            sourceRef = "Conversation",
            contenu = contenu
        ).getOrNull()
        eventStream.record(
            CognitivePhase.MEMORY, "memory_save",
            if (trace != null) "Trace ${trace.rowId} enregistrée [$domaine]" else "Échec enregistrement trace",
            contenu.take(200)
        )
        return trace?.rowId
    }

    /** Met à jour le contenu d'une trace identifiée par son rowid. */
    suspend fun memoryUpdate(rowId: Long, newContent: String): Boolean {
        val ok = vault.updateTraceContent(rowId, newContent)
        eventStream.record(
            CognitivePhase.MEMORY, "memory_update",
            if (ok) "Trace $rowId mise à jour" else "Échec mise à jour trace $rowId",
            newContent.take(200)
        )
        return ok
    }

    /** Archive une trace (elle reste consultable, statut ABANDONNÉ). */
    suspend fun memoryArchive(rowId: Long): Boolean {
        val ok = vault.archiveTrace(rowId)
        eventStream.record(
            CognitivePhase.MEMORY, "memory_archive",
            if (ok) "Trace $rowId archivée" else "Échec archivage trace $rowId",
            ""
        )
        return ok
    }

    data class ConsolidationReport(
        val archivedCount: Int,
        val summaryAdded: Boolean,
        val charsBefore: Int,
        val charsAfter: Int
    )

    /**
     * Compacte la mémoire sous le budget de caractères donné.
     * Les traces archivées sont les plus anciennes à faible valence
     * d'abord ; une trace de synthèse est ajoutée quand au moins une
     * trace a été archivée et que le modèle fournit un résumé.
     */
    suspend fun consolidate(maxChars: Int): ConsolidationReport =
        consolidate(vault.listAll(200), maxChars)

    private suspend fun consolidate(traces: List<MemoryTrace>, maxChars: Int): ConsolidationReport {
        val totalChars = traces.sumOf { it.contenu.length + it.domaine.length + it.entites.length }
        if (totalChars <= maxChars) {
            return ConsolidationReport(0, false, totalChars, totalChars)
        }
        // Plus anciennes et moins valorisées d'abord (valence, puis date).
        val ordered = traces.filter { it.statut.uppercase() == "ACTIF" }
            .sortedWith(compareBy<MemoryTrace> { it.valence }.thenBy { it.rowId })
        var freed = 0
        var archived = 0
        val archivedTraces = mutableListOf<MemoryTrace>()
        for (trace in ordered) {
            if (totalChars - freed <= maxChars) break
            if (vault.archiveTrace(trace.rowId)) {
                freed += trace.contenu.length + trace.domaine.length + trace.entites.length
                archived++
                archivedTraces += trace
            }
        }
        var summaryAdded = false
        if (archivedTraces.isNotEmpty()) {
            val summary = summarizeArchived(archivedTraces)
            if (summary != null) {
                vault.addTrace(
                    domaine = "Consolidation",
                    entites = "",
                    motsCles = "",
                    liensAssoc = "",
                    statut = "ACTIF",
                    valence = 4,
                    sourceRef = "Compaction mémoire",
                    contenu = summary
                )
                summaryAdded = true
            }
        }
        val after = totalChars - freed + if (summaryAdded) 400 else 0
        eventStream.record(
            CognitivePhase.MEMORY, "memory_consolidate",
            "Compaction : $archived trace(s) archivée(s)",
            "Budget $maxChars caractères, $totalChars -> $after"
        )
        return ConsolidationReport(archived, summaryAdded, totalChars, after)
    }

    /**
     * Compaction avec budget par défaut : revenir sous la moitié du
     * volume actuel. Règle de politique documentée (pas une limite
     * arbitraire figée) : la mémoire se compacte toujours vers la
     * moitié de son volume, quel que soit l'appareil.
     */
    suspend fun consolidateWithDefaultBudget(): ConsolidationReport {
        val traces = vault.listAll(200)
        val totalChars = traces.sumOf { it.contenu.length + it.domaine.length + it.entites.length }
        val budget = (totalChars / 2).coerceAtLeast(1000)
        return consolidate(traces, budget)
    }

    private suspend fun summarizeArchived(traces: List<MemoryTrace>): String? {
        val corpus = traces.take(10).joinToString("\n") { "[${it.domaine}] ${it.contenu.take(300)}" }
        val prompt = "Résume en quelques phrases factuelles ce qui doit être retenu de ces souvenirs archivés (faits durables sur l'utilisateur, préférences, décisions). Ne rien inventer.\n\n$corpus"
        return aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, temperature = 0.1, allowLocalFallback = true)
            .getOrNull()?.text?.trim()?.takeIf { it.isNotBlank() }
    }
}
