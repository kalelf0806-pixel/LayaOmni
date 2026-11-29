package com.bennoura.laya.core.ai

import android.content.Context
import android.os.PowerManager
import com.bennoura.laya.core.hardware.HardwareProfiler
import com.bennoura.laya.core.security.LocalBackendChoice
import com.bennoura.laya.core.security.LocalLlmConfig
import com.bennoura.laya.core.security.SecretVault
import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.Executors

data class LocalGenerationResult(val text: String, val backendUsed: String, val thermalWarning: Boolean)

class LocalGemmaEngine(
    context: Context,
    private val vault: SecretVault,
    private val profiler: HardwareProfiler
) {
    private val appContext = context.applicationContext
    private val singleDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + singleDispatcher)

    private var engine: Engine? = null
    private var loadedSignature: String? = null
    private var activeBackendLabel: String = "CPU"
    private var unloadJob: Job? = null

    suspend fun generate(systemInstruction: String, prompt: String): Result<LocalGenerationResult> = withContext(singleDispatcher) {
        val modelPath = vault.getLocalModelPath()
        val file = File(modelPath)
        if (!file.exists() || !file.canRead()) {
            return@withContext Result.failure(IllegalStateException("Modèle local inaccessible : $modelPath"))
        }

        val cfg = vault.getLocalLlmConfig()
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        val isHot = pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

        return@withContext runCatching {
            val (eng, backendLabel) = ensureLoadedOnSingleThread(modelPath, cfg)
            val convCfg = ConversationConfig(
                systemInstruction = if (systemInstruction.isNotBlank()) Contents.of(systemInstruction) else null,
                samplerConfig = SamplerConfig(
                    topK = cfg.topK,
                    topP = cfg.topP.toDouble(),
                    temperature = cfg.temperature.toDouble()
                )
            )
            val reply = eng.createConversation(convCfg).use { conv ->
                conv.sendMessage(prompt.take(cfg.maxPromptChars)).toString().trim()
            }
            if (isHot) unloadInternal() else scheduleAutoUnload(cfg.autoUnloadSec)
            LocalGenerationResult(
                text = reply.ifBlank { error("Réponse vide du modèle local.") },
                backendUsed = backendLabel,
                thermalWarning = isHot
            )
        }
    }

    private fun ensureLoadedOnSingleThread(modelPath: String, cfg: LocalLlmConfig): Pair<Engine, String> {
        val sig = "$modelPath|${cfg.backend}|${cfg.maxNumTokens}"
        if (engine != null && loadedSignature == sig) return engine!! to activeBackendLabel
        unloadInternal()

        val hw = profiler.inspect()
        val isNpuModel = "npu" in File(modelPath).name.lowercase() || "qualcomm" in File(modelPath).name.lowercase()
        val npuSafe = hw.hasCdspRpc && hw.hasQualcommDispatchLib && hw.installedNpuLibs.any { it.startsWith("libQnnHtp") } && isNpuModel

        if (cfg.backend == LocalBackendChoice.NPU && !npuSafe) {
            error("NPU indisponible sur ce fichier/matériel (requiert libLiteRtDispatch_Qualcomm.so + QNN + modèle *-npu.litertlm). Passe en AUTO ou GPU.")
        }

        val candidates: List<Pair<Backend, String>> = when (cfg.backend) {
            LocalBackendChoice.NPU -> listOf(Backend.NPU(profiler.npuLibsDir.absolutePath) to "NPU")
            LocalBackendChoice.GPU -> listOf(Backend.GPU() to "GPU", Backend.CPU() to "CPU")
            LocalBackendChoice.CPU -> listOf(Backend.CPU() to "CPU")
            LocalBackendChoice.AUTO -> buildList {
                if (npuSafe) add(Backend.NPU(profiler.npuLibsDir.absolutePath) to "NPU")
                if (hw.hasOpenCl) add(Backend.GPU() to "GPU")
                add(Backend.CPU() to "CPU")
            }
        }

        val cachePath = appContext.cacheDir.absolutePath
        for ((backend, label) in candidates) {
            val candidate = Engine(
                EngineConfig(
                    modelPath = modelPath,
                    backend = backend,
                    maxNumTokens = cfg.maxNumTokens,
                    cacheDir = cachePath
                )
            )
            if (runCatching { candidate.initialize() }.isSuccess) {
                engine = candidate
                loadedSignature = sig
                activeBackendLabel = label
                return candidate to label
            }
        }
        error("Échec initialisation LiteRT-LM sur $modelPath")
    }

    private fun scheduleAutoUnload(sec: Int) {
        unloadJob?.cancel()
        unloadJob = scope.launch {
            delay(sec * 1000L)
            unloadInternal()
        }
    }

    fun unload() { scope.launch { unloadInternal() } }

    private fun unloadInternal() {
        runCatching { engine?.close() }
        engine = null
        loadedSignature = null
    }
}
