package com.bennoura.laya.core.ai

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import com.bennoura.laya.core.hardware.HardwareProfiler
import com.bennoura.laya.core.security.LocalBackendChoice
import com.bennoura.laya.core.security.LocalLlmConfig
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.LayaLogger
import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.Executors

data class LocalAttachment(val path: String, val kind: AttachmentKind)
enum class AttachmentKind { IMAGE, AUDIO }
data class LocalGenerationResult(val text: String, val backendUsed: String, val thermalWarning: Boolean)

class LocalGemmaEngine(
    context: Context,
    private val vault: SecretVault,
    private val profiler: HardwareProfiler,
    private val logger: LayaLogger
) {
    private val appContext = context.applicationContext
    private val singleDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + singleDispatcher)

    private var engine: Engine? = null
    private var activeConversation: Conversation? = null
    private var loadedSignature: String? = null
    private var activeConvSignature: String? = null
    private var activeBackendLabel: String = "CPU"
    private var unloadJob: Job? = null

    suspend fun generate(
        systemInstruction: String,
        prompt: String,
        keepConversation: Boolean = false,
        attachments: List<LocalAttachment> = emptyList()
    ): Result<LocalGenerationResult> = withContext(singleDispatcher) {
        val modelPath = vault.getLocalModelPath()
        val file = File(modelPath)
        val hasAllFiles = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
        if (!file.exists() || !file.canRead()) {
            val diag = "Modèle local inaccessible : $modelPath (exists=${file.exists()}, canRead=${file.canRead()}, accesFichiers=$hasAllFiles)"
            logger.error("LocalGemma", diag)
            return@withContext Result.failure(IllegalStateException(diag))
        }

        val cfg = vault.getLocalLlmConfig()
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        val isHot = pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE

        // Plafond caracteres sur pour ne jamais depasser maxNumTokens (entree + KV + sortie)
        val imgCount = attachments.count { it.kind == AttachmentKind.IMAGE }
        val maxLocalImages = ((cfg.maxNumTokens - 512) / 260).coerceAtLeast(0)
        if (imgCount > maxLocalImages) {
            return@withContext Result.failure(IllegalStateException("Mode Local (${cfg.maxNumTokens} tokens Système) limité à $maxLocalImages image(s) max ($imgCount envoyée(s)). Passe en mode Cloud ou réduis le nombre d'images."))
        }
        val mediaTokensEst = attachments.size * 260
        val safeChars = minOf(cfg.maxPromptChars, ((cfg.maxNumTokens - 350 - mediaTokensEst).coerceAtLeast(256)) * 2)

        for (attempt in 1..2) {
            val res = runCatching {
                val (eng, backendLabel) = ensureLoaded(modelPath, cfg)
                val conv = if (keepConversation && attempt == 1 && activeConversation != null && activeConvSignature == loadedSignature) {
                    activeConversation!!
                } else {
                    runCatching { activeConversation?.close() }
                    activeConversation = null
                    val convCfg = ConversationConfig(
                        systemInstruction = if (systemInstruction.isNotBlank()) Contents.of(systemInstruction.take(400)) else null,
                        samplerConfig = SamplerConfig(topK = cfg.topK, topP = cfg.topP.toDouble(), temperature = cfg.temperature.toDouble())
                    )
                    eng.createConversation(convCfg).also {
                        if (keepConversation) { activeConversation = it; activeConvSignature = loadedSignature }
                    }
                }

                val limit = if (attempt == 1) safeChars else (safeChars / 2).coerceAtLeast(600)
                val parts = buildList {
                    attachments.forEach { att ->
                        when (att.kind) {
                            AttachmentKind.IMAGE -> add(Content.ImageFile(att.path))
                            AttachmentKind.AUDIO -> add(Content.AudioFile(att.path))
                        }
                    }
                    add(Content.Text(prompt.take(limit)))
                }

                val reply = if (keepConversation) conv.sendMessage(Contents.of(parts)).toString().trim()
                else conv.use { it.sendMessage(Contents.of(parts)).toString().trim() }

                if (isHot) unloadInternal() else scheduleAutoUnload(cfg.autoUnloadSec)
                LocalGenerationResult(reply.ifBlank { error("Réponse vide du modèle local.") }, backendLabel, isHot)
            }

            if (res.isSuccess) return@withContext res

            val err = res.exceptionOrNull()
            logger.error("LocalGemma", "Tentative $attempt échouée -> reset conversation", err)
            runCatching { activeConversation?.close() }
            activeConversation = null
            activeConvSignature = null
            val msg = err?.message.orEmpty()
            if (attempt == 1 && ("too long" in msg || "state: 7" in msg || "INVALID_ARGUMENT" in msg)) {
                continue
            }
            return@withContext Result.failure(err ?: IllegalStateException("Erreur Gemma 4 local"))
        }
        Result.failure(IllegalStateException("Échec Gemma 4 local après réinitialisation."))
    }

    fun resetConversation() {
        scope.launch { runCatching { activeConversation?.close() }; activeConversation = null; activeConvSignature = null }
    }

    private fun ensureLoaded(modelPath: String, cfg: LocalLlmConfig): Pair<Engine, String> {
        val sig = "$modelPath|${cfg.backend}|${cfg.maxNumTokens}"
        if (engine != null && loadedSignature == sig) return engine!! to activeBackendLabel
        unloadInternal()

        val hw = profiler.inspect()
        val isNpuModel = "npu" in File(modelPath).name.lowercase()
        val npuSafe = hw.hasCdspRpc && hw.hasQualcommDispatchLib && hw.installedNpuLibs.any { it.startsWith("libQnnHtp") } && isNpuModel
        if (cfg.backend == LocalBackendChoice.NPU && !npuSafe) error("NPU indisponible sur ce modèle/matériel.")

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
            val withMM = Engine(EngineConfig(modelPath, backend, visionBackend = Backend.GPU(), audioBackend = Backend.CPU(), maxNumTokens = cfg.maxNumTokens, cacheDir = cachePath))
            if (runCatching { withMM.initialize() }.isSuccess) { engine = withMM; loadedSignature = sig; activeBackendLabel = label; return withMM to label }
            val textOnly = Engine(EngineConfig(modelPath, backend, maxNumTokens = cfg.maxNumTokens, cacheDir = cachePath))
            if (runCatching { textOnly.initialize() }.isSuccess) { engine = textOnly; loadedSignature = sig; activeBackendLabel = label; return textOnly to label }
        }
        error("Échec initialisation LiteRT-LM sur $modelPath")
    }

    private fun scheduleAutoUnload(sec: Int) {
        unloadJob?.cancel()
        unloadJob = scope.launch { delay(sec * 1000L); unloadInternal() }
    }

    fun unload() { scope.launch { unloadInternal() } }

    private fun unloadInternal() {
        runCatching { activeConversation?.close() }; activeConversation = null; activeConvSignature = null
        runCatching { engine?.close() }; engine = null; loadedSignature = null
    }
}
