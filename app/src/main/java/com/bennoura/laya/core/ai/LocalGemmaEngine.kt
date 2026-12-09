package com.bennoura.laya.core.ai

import android.content.Context
import android.os.Build
import android.os.Environment
import com.bennoura.laya.core.hardware.HardwareProfiler
import com.bennoura.laya.core.security.LocalBackendChoice
import com.bennoura.laya.core.security.LocalLlmConfig
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.LayaLogger
import com.bennoura.laya.core.storage.StorageGuard
import com.google.ai.edge.litertlm.*
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.Executors

data class LocalAttachment(val path: String, val kind: AttachmentKind, val displayName: String = File(path).name)
enum class AttachmentKind { IMAGE, AUDIO }
data class LocalGenerationResult(val text: String, val backendUsed: String, val thermalWarning: Boolean)

class LocalGemmaEngine(
    context: Context,
    private val vault: SecretVault,
    private val profiler: HardwareProfiler,
    private val logger: LayaLogger,
    private val storageGuard: StorageGuard? = null
) {
    private val appContext = context.applicationContext
    private val singleDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + singleDispatcher)

    private var engine: Engine? = null
    private var activeConversation: Conversation? = null
    private var loadedSignature: String? = null
    private var loadedHasVision: Boolean = false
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
        // ÉTAPE 5 — capacité 100 % dynamique : aucune limite fixe.
        // Tokens, images et budget prompt sont calculés à partir de la
        // RAM libre, des cœurs, du niveau thermique, de la taille du
        // modèle et du backend actif (voir HardwareProfiler).
        val capacity = profiler.computeCapacity(modelPath, cfg.backend, cfg)
        val isHot = capacity.thermalDerate < 0.5f

        val imgCount = attachments.count { it.kind == AttachmentKind.IMAGE }
        val maxLocalImages = capacity.maxImages
        if (imgCount > maxLocalImages) {
            return@withContext Result.failure(
                IllegalStateException("Mode Local (${capacity.reason}) limité à $maxLocalImages image(s) max ($imgCount envoyée(s)). Passe en mode Cloud ou réduis le nombre d'images.")
            )
        }
        // Gemma-3 : l'encodeur vision produit 256 tokens par image
        // (constante d'architecture du modèle, pas un plafond arbitraire).
        val mediaTokensEst = attachments.size * 256
        // Réserve système = 25 % du budget tokens ; prompt = 2 car./token.
        val systemReserveTokens = capacity.maxTokens / 4
        val safeChars = minOf(
            capacity.maxPromptChars,
            ((capacity.maxTokens - systemReserveTokens - mediaTokensEst).coerceAtLeast(256)) * 2
        )

        for (attempt in 1..2) {
            val res = runCatching {
                val (eng, backendLabel) = ensureLoaded(modelPath, cfg, needVision = (imgCount > 0))
                if (imgCount > 0 && !loadedHasVision) {
                    error("Ce modèle local n'a pas pu initialiser son encodeur vision (GPU et CPU ont échoué).")
                }

                // Nouvelle conversation propre lorsqu'on envoie des images (evite la saturation du cache multimodal)
                val reuseConv = keepConversation && attempt == 1 && imgCount == 0 && activeConversation != null && activeConvSignature == loadedSignature
                val conv = if (reuseConv) {
                    activeConversation!!
                } else {
                    runCatching { activeConversation?.close() }
                    activeConversation = null
                    val convCfg = ConversationConfig(
                        systemInstruction = if (systemInstruction.isNotBlank()) Contents.of(systemInstruction.take(systemReserveTokens * 2)) else null,
                        samplerConfig = SamplerConfig(topK = cfg.topK, topP = cfg.topP.toDouble(), temperature = cfg.temperature.toDouble())
                    )
                    eng.createConversation(convCfg).also {
                        if (keepConversation && imgCount == 0) {
                            activeConversation = it
                            activeConvSignature = loadedSignature
                        }
                    }
                }

                val limit = if (attempt == 1) safeChars else (safeChars / 2).coerceAtLeast(600)
                val parts = buildList {
                    attachments.forEachIndexed { idx, att ->
                        val f = File(att.path)
                        if (f.exists()) {
                            when (att.kind) {
                                AttachmentKind.IMAGE -> { add(Content.Text("Image #${idx + 1} (${att.displayName}) :")); add(Content.ImageBytes(f.readBytes())) }
                                AttachmentKind.AUDIO -> { add(Content.Text("Audio #${idx + 1} (${att.displayName}) :")); add(Content.AudioFile(att.path)) }
                            }
                        }
                    }
                    add(Content.Text(prompt.take(limit)))
                }

                val reply = if (keepConversation && imgCount == 0) conv.sendMessage(Contents.of(parts)).toString().trim()
                else conv.use { it.sendMessage(Contents.of(parts)).toString().trim() }

                if (isHot) unloadInternal() else scheduleAutoUnload(capacity.autoUnloadSec)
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

    private fun ensureLoaded(modelPath: String, cfg: LocalLlmConfig, needVision: Boolean): Pair<Engine, String> {
        // ÉTAPE 5 — la signature suit la capacité dynamique : si la RAM
        // ou la température change, le moteur est rechargé avec le bon
        // budget de tokens et d'images.
        val capacity = profiler.computeCapacity(modelPath, cfg.backend, cfg)
        val sig = "$modelPath|${cfg.backend}|${capacity.maxTokens}|img=${capacity.maxImages}|v=$needVision"
        if (engine != null && (loadedSignature == sig || (!needVision && loadedSignature?.startsWith("$modelPath|${cfg.backend}|${capacity.maxTokens}|") == true))) {
            if (!needVision || loadedHasVision) return engine!! to activeBackendLabel
        }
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

        // Cache LiteRT : dossier du modèle si inscriptible, sinon le
        // dossier Temp de Download/LayaOmni (cache transitoire du moteur,
        // pas des données utilisateur). Le cacheDir Android n'est plus
        // qu'un dernier repli si le stockage n'est pas prêt.
        val modelDir = File(modelPath).parentFile
        val cachePath = when {
            modelDir != null && modelDir.canWrite() -> modelDir.absolutePath
            storageGuard?.isStorageReady == true -> storageGuard.tempDir.absolutePath
            else -> appContext.cacheDir.absolutePath
        }

        for ((backend, label) in candidates) {
            // 1. Vision GPU + Audio CPU + maxNumImages dynamique
            val mmGpu = Engine(
                EngineConfig(
                    modelPath = modelPath,
                    backend = backend,
                    visionBackend = Backend.GPU(),
                    audioBackend = Backend.CPU(),
                    maxNumTokens = capacity.maxTokens,
                    maxNumImages = capacity.maxImages,
                    cacheDir = cachePath
                )
            )
            if (runCatching { mmGpu.initialize() }.isSuccess) {
                engine = mmGpu; loadedSignature = sig; loadedHasVision = true; activeBackendLabel = "$label+VisGPU"
                return mmGpu to activeBackendLabel
            }

            // 2. Vision CPU + Audio CPU + maxNumImages dynamique (plus fiable quand le decoder prend deja la VRAM GPU)
            val mmCpu = Engine(
                EngineConfig(
                    modelPath = modelPath,
                    backend = backend,
                    visionBackend = Backend.CPU(),
                    audioBackend = Backend.CPU(),
                    maxNumTokens = capacity.maxTokens,
                    maxNumImages = capacity.maxImages,
                    cacheDir = cachePath
                )
            )
            if (runCatching { mmCpu.initialize() }.isSuccess) {
                engine = mmCpu; loadedSignature = sig; loadedHasVision = true; activeBackendLabel = "$label+VisCPU"
                return mmCpu to activeBackendLabel
            }

            // 3. Repli Texte seul uniquement si l'utilisateur n'envoie pas d'image
            if (!needVision) {
                val textOnly = Engine(EngineConfig(modelPath = modelPath, backend = backend, maxNumTokens = capacity.maxTokens, cacheDir = cachePath))
                if (runCatching { textOnly.initialize() }.isSuccess) {
                    engine = textOnly; loadedSignature = sig; loadedHasVision = false; activeBackendLabel = label
                    return textOnly to label
                }
            }
        }
        error("Échec initialisation LiteRT-LM (${if (needVision) "Vision" else "Texte"}) sur $modelPath")
    }

    private fun scheduleAutoUnload(sec: Int) {
        unloadJob?.cancel()
        unloadJob = scope.launch { delay(sec * 1000L); unloadInternal() }
    }

    fun unload() { scope.launch { unloadInternal() } }

    private fun unloadInternal() {
        runCatching { activeConversation?.close() }; activeConversation = null; activeConvSignature = null
        runCatching { engine?.close() }; engine = null; loadedSignature = null; loadedHasVision = false
    }
}
