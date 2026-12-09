package com.bennoura.laya.core.agent

import com.bennoura.laya.core.storage.StorageGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Bus d'événements cognitifs unifié (inspiré d'OpenHands).
 *
 * Chaque perception (capteurs [com.bennoura.laya.core.robot.RobotBody]),
 * chaque décision (Passe 1 sémantique), chaque action (Passe 2 :
 * exécution d'un skill ou génération) et chaque observation (résultat,
 * erreur, correction) est consignée dans un flux d'événements structuré
 * et horodaté. Le flux est :
 * - consultable en direct (l'écran Assistant affiche les étapes),
 * - rejouable : [replay] rejoue les événements d'une session dans
 *   l'ordre, pour rejouer un raisonnement ou le transmettre à un
 *   futur corps robotique humanoïde (même contrats RobotBody),
 * - persistant : [saveSnapshot] / [loadSnapshot] écrivent et relisent
 *   `System/cognitive_events.jsonl` (une ligne JSON par événement,
 *   borné aux événements les plus récents).
 *
 * Aucun contenu utilisateur n'est interprété ici : le bus ne fait que
 * consigner ce que le cerveau a perçu, décidé et observé.
 */
enum class CognitivePhase {
    PERCEPTION, DECISION, ACTION, OBSERVATION, CORRECTION, MEMORY, CAPITALIZATION
}

enum class StepState { RUNNING, DONE, FAILED, SKIPPED }

data class CognitiveStep(
    val id: String,
    val phase: CognitivePhase,
    val label: String,
    val detail: String = "",
    val state: StepState = StepState.RUNNING
)

data class CognitiveEvent(
    val id: String,
    val timestampMs: Long,
    val phase: CognitivePhase,
    val kind: String,
    val summary: String,
    val detail: String = ""
)

class CognitiveEventStream(private val storageGuard: StorageGuard? = null) {

    /** Tampon en mémoire : les événements les plus récents sont gardés. */
    private val events = ArrayDeque<CognitiveEvent>()
    private val steps = LinkedHashMap<String, CognitiveStep>()
    private val lock = Any()

    fun record(phase: CognitivePhase, kind: String, summary: String, detail: String = ""): CognitiveEvent {
        val ev = CognitiveEvent(
            id = UUID.randomUUID().toString().take(8),
            timestampMs = System.currentTimeMillis(),
            phase = phase,
            kind = kind,
            summary = summary,
            detail = detail
        )
        synchronized(lock) {
            events.addLast(ev)
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
        return ev
    }

    /** Ouvre une étape visible dans le cockpit (état RUNNING). */
    fun beginStep(phase: CognitivePhase, label: String, detail: String = ""): CognitiveStep {
        val step = CognitiveStep(
            id = UUID.randomUUID().toString().take(8),
            phase = phase,
            label = label,
            detail = detail,
            state = StepState.RUNNING
        )
        synchronized(lock) {
            steps[step.id] = step
            while (steps.size > MAX_STEPS) {
                val oldest = steps.keys.firstOrNull() ?: break
                steps.remove(oldest)
            }
        }
        return step
    }

    fun finishStep(step: CognitiveStep, state: StepState = StepState.DONE, detail: String = step.detail) {
        synchronized(lock) { steps[step.id] = step.copy(state = state, detail = detail) }
    }

    fun failStep(step: CognitiveStep, detail: String) = finishStep(step, StepState.FAILED, detail)

    /** Étapes courantes, dans l'ordre d'ouverture (pour le cockpit). */
    fun currentSteps(): List<CognitiveStep> = synchronized(lock) { steps.values.toList() }

    /** Événements de la session, dans l'ordre chronologique. */
    fun events(): List<CognitiveEvent> = synchronized(lock) { events.toList() }

    /** Rejoue le flux : mêmes événements, même ordre — point d'entrée
     *  pour un futur corps robotique ou pour rejouer un raisonnement. */
    fun replay(): List<CognitiveEvent> = events()

    fun clearSteps() { synchronized(lock) { steps.clear() } }

    fun clear() {
        synchronized(lock) { events.clear(); steps.clear() }
    }

    private fun snapshotFile(): File? {
        val guard = storageGuard ?: return null
        if (!guard.isStorageReady) return null
        return File(guard.systemDir, "cognitive_events.jsonl")
    }

    suspend fun saveSnapshot(): Boolean = withContext(Dispatchers.IO) {
        val file = snapshotFile() ?: return@withContext false
        runCatching {
            file.parentFile?.mkdirs()
            val lines = events().takeLast(MAX_EVENTS).joinToString("\n") { ev ->
                JSONObject().apply {
                    put("id", ev.id)
                    put("ts", ev.timestampMs)
                    put("phase", ev.phase.name)
                    put("kind", ev.kind)
                    put("summary", ev.summary)
                    put("detail", ev.detail)
                }.toString()
            }
            file.writeText(lines, Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    suspend fun loadSnapshot(): List<CognitiveEvent> = withContext(Dispatchers.IO) {
        val file = snapshotFile() ?: return@withContext emptyList()
        if (!file.exists()) return@withContext emptyList()
        runCatching {
            file.readLines(Charsets.UTF_8).mapNotNull { line ->
                runCatching {
                    val o = JSONObject(line)
                    CognitiveEvent(
                        id = o.optString("id", ""),
                        timestampMs = o.optLong("ts", 0L),
                        phase = runCatching { CognitivePhase.valueOf(o.optString("phase", "OBSERVATION")) }
                            .getOrDefault(CognitivePhase.OBSERVATION),
                        kind = o.optString("kind", ""),
                        summary = o.optString("summary", ""),
                        detail = o.optString("detail", "")
                    ).takeIf { it.id.isNotBlank() }
                }.getOrNull()
            }.also { loaded ->
                synchronized(lock) {
                    events.clear()
                    events.addAll(loaded.takeLast(MAX_EVENTS))
                }
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        /** Bornes du tampon : assez pour une session, sans croissance
         *  sans fin en RAM (frugalité : le flux ne retient que le récent). */
        const val MAX_EVENTS = 200
        const val MAX_STEPS = 12
    }
}
