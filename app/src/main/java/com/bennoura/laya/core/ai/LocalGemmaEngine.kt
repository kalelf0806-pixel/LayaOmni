package com.bennoura.laya.core.ai

import android.content.Context
import com.bennoura.laya.core.security.SecretVault
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.Executors

/**
 * Moteur LiteRT-LM officiel pour fichiers .litertlm (Gemma 4 GPU/CPU).
 * Un seul executor dédié possède l'Engine (règle stricte anti-crash JNI)
 * avec déchargement automatique après 3 min d'inactivité ou sur pression RAM.
 */
class LocalGemmaEngine(
    context: Context,
    private val vault: SecretVault
) {
    private val appContext = context.applicationContext
    private val singleDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + singleDispatcher)

    private var engine: Engine? = null
    private var loadedPath: String? = null
    private var unloadJob: Job? = null

    suspend fun generate(systemInstruction: String, prompt: String): Result<String> = withContext(singleDispatcher) {
        val modelPath = vault.getLocalModelPath()
        val file = File(modelPath)
        if (!file.exists() || !file.canRead()) {
            return@withContext Result.failure(IllegalStateException("Modèle local inaccessible : $modelPath"))
        }
        return@withContext runCatching {
            val eng = ensureLoadedOnSingleThread(modelPath)
            val convCfg = ConversationConfig(
                systemInstruction = if (systemInstruction.isNotBlank()) Contents.of(systemInstruction) else null,
                samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.2)
            )
            val text = eng.createConversation(convCfg).use { conv ->
                conv.sendMessage(prompt.take(10_000)).toString().trim()
            }
            scheduleAutoUnload()
            text.ifBlank { error("Réponse vide du modèle local.") }
        }
    }

    private fun ensureLoadedOnSingleThread(modelPath: String): Engine {
        if (engine != null && loadedPath == modelPath) return engine!!
        unloadInternal()

        val cachePath = appContext.cacheDir.absolutePath
        // Tente GPU OpenCL d'abord, puis bascule CPU XNNPACK si le pilote GPU échoue
        for (backend in listOf(Backend.GPU(), Backend.CPU())) {
            val candidate = Engine(EngineConfig(modelPath = modelPath, backend = backend, cacheDir = cachePath))
            val ok = runCatching { candidate.initialize() }.isSuccess
            if (ok) {
                engine = candidate
                loadedPath = modelPath
                return candidate
            }
        }
        error("Impossible d'initialiser LiteRT-LM (GPU ni CPU) sur $modelPath")
    }

    private fun scheduleAutoUnload() {
        unloadJob?.cancel()
        unloadJob = scope.launch {
            delay(180_000L)
            unloadInternal()
        }
    }

    fun unload() {
        scope.launch { unloadInternal() }
    }

    private fun unloadInternal() {
        runCatching { engine?.close() }
        engine = null
        loadedPath = null
    }
}
