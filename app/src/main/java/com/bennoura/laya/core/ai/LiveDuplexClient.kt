package com.bennoura.laya.core.ai

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import com.bennoura.laya.core.db.CognitiveMemoryVault
import com.bennoura.laya.core.db.SkillDao
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.LayaLogger
import com.bennoura.laya.core.storage.StorageGuard
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillRegistry
import com.bennoura.laya.skills.core.SkillResult
import com.bennoura.laya.skills.core.SkillStagingStore
import com.bennoura.laya.skills.core.isSkillApprovedForExecution
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okio.ByteString
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LiveDuplexClient(
    private val http: OkHttpClient,
    private val discovery: DynamicModelDiscovery,
    private val vault: SecretVault,
    private val storageGuard: StorageGuard,
    private val logger: LayaLogger? = null,
    private val memoryVault: CognitiveMemoryVault? = null,
    private var skillDao: SkillDao? = null,
    private val skillRegistryProvider: (() -> SkillRegistry)? = null,
    private val skillContextProvider: (() -> SkillContext)? = null
) {
    fun rebindSkillDao(dao: SkillDao) { skillDao = dao }

    private val json = Json { ignoreUnknownKeys = true }
    private val ctrlTokenRx = Regex("""<ctrl\d+>""")
    private fun cleanLiveChunk(s: String): String = ctrlTokenRx.replace(s, "")
    private var ws: WebSocket? = null
    private var audioJob: Job? = null
    private var fallbackMicJob: Job? = null
    private var sessionScope: CoroutineScope? = null
    private var track: AudioTrack? = null
    val sessionOpen = AtomicBoolean(false)
    private val starting = AtomicBoolean(false)
    private val setupCompleteReceived = AtomicBoolean(false)
    private val speakerActiveUntilMs = AtomicLong(0L)

    @SuppressLint("MissingPermission")
    suspend fun start(
        onStatus: (String) -> Unit,
        onTranscript: (String) -> Unit,
        onTurnComplete: () -> Unit = {},
        onUserTranscript: (String) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        if (!starting.compareAndSet(false, true)) return@withContext sessionOpen.get()
        try {
            val key = vault.getGeminiApiKeys().firstOrNull() ?: run {
                starting.set(false)
                onStatus("Aucune clé Gemini")
                return@withContext false
            }
            val liveModels = discovery.discoverAllModels(key).filter { "bidiGenerateContent" in it.supportedMethods }
            val spec = liveModels.firstOrNull { "transcribe" !in it.id.lowercase() } ?: liveModels.firstOrNull()
                ?: run {
                    starting.set(false)
                    onStatus("Aucun modèle Live découvert")
                    return@withContext false
                }
            val bidiPath = vault.getLiveBidiServicePath().replace("{version}", spec.apiVersion)
            if (bidiPath.isBlank()) {
                starting.set(false)
                onStatus("Chemin Live non configuré")
                return@withContext false
            }

            val personaText = runCatching { storageGuard.personaFile.readText(Charsets.UTF_8) }
                .getOrDefault("").take(12_000)
            val memTraces = runCatching { memoryVault?.listAll(50).orEmpty() }.getOrDefault(emptyList())
            val memBlock = if (memTraces.isNotEmpty()) {
                buildString {
                    append("\n\n=== MÉMOIRE PERSONNELLE DE L'UTILISATEUR (${memTraces.size} traces) ===\n")
                    memTraces.forEach { t -> append("- [${t.statut}][${t.domaine}] ${t.contenu}\n") }
                }.take(5_000)
            } else ""

            val staging = SkillStagingStore(storageGuard)
            val approvedSkills = runCatching { skillDao?.getAllSnapshot().orEmpty() }.getOrDefault(emptyList())
                .filter { (it.isNative || it.isDynamic) && isSkillApprovedForExecution(it, staging) }
            val toolFnDecls = buildJsonArray {
                approvedSkills.forEach { sk ->
                    add(buildJsonObject {
                        put("name", sk.id)
                        put("description", "${sk.name} — ${sk.description.take(160)}")
                        put("parameters", buildJsonObject {
                            put("type", "OBJECT")
                            put("properties", buildJsonObject {
                                put("query", buildJsonObject {
                                    put("type", "STRING")
                                    put("description", "Demande ou argument en langage naturel pour cet outil.")
                                })
                            })
                            put("required", buildJsonArray { add("query") })
                        })
                    })
                }
            }

            val liveSystemPrompt = buildString {
                if (personaText.isNotBlank()) append(personaText).append("\n\n")
                append("Date du jour : ${LocalDate.now()}.")
                append("\nCe profil cognitif ne peut pas générer d'images ni de vidéos. Ne propose jamais de créer, générer ou produire une image ou une vidéo ; propose uniquement des réponses textuelles ou des actions réellement disponibles.")
                if (approvedSkills.isNotEmpty()) {
                    append("\nTu disposes des outils LayaOmni déclarés via function calling (dont laya_files pour lire/modifier Download/LayaOmni/, weather_now, memory_save, memory_update, math_calc, etc.). Utilise-les dès que l'utilisateur demande une action réelle ou des données locales.")
                }
                append(memBlock)
            }.trim()

            val voiceName = vault.getTtsVoiceName().trim()
            val url = "wss://${discovery.wsHostFor(spec.apiVersion)}/$bidiPath"
            val outBuf = AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(24000)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(outBuf.coerceAtLeast(16384))
                .build().apply {
                    if (state == AudioTrack.STATE_INITIALIZED) play()
                    else logger?.error("LiveDuplex", "AudioTrack non initialisé (state=$state)")
                }

            sessionScope?.cancel()
            sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

            ws = http.newWebSocket(
                Request.Builder().url(url).header("x-goog-api-key", key).build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        sessionOpen.set(true)
                        starting.set(false)
                        setupCompleteReceived.set(false)
                        val setup = buildJsonObject {
                            put("setup", buildJsonObject {
                                put("model", "models/${spec.id}")
                                put("generationConfig", buildJsonObject {
                                    put("responseModalities", buildJsonArray { add("AUDIO") })
                                    if (voiceName.isNotBlank()) {
                                        put("speechConfig", buildJsonObject {
                                            put("voiceConfig", buildJsonObject {
                                                put("prebuiltVoiceConfig", buildJsonObject {
                                                    put("voiceName", voiceName)
                                                })
                                            })
                                        })
                                    }
                                })
                                put("outputAudioTranscription", buildJsonObject {})
                                put("inputAudioTranscription", buildJsonObject {})
                                if (liveSystemPrompt.isNotBlank()) {
                                    put("systemInstruction", buildJsonObject {
                                        put("parts", buildJsonArray {
                                            add(buildJsonObject { put("text", liveSystemPrompt) })
                                        })
                                    })
                                }
                                if (toolFnDecls.isNotEmpty() && skillRegistryProvider != null && skillContextProvider != null) {
                                    put("tools", buildJsonArray {
                                        add(buildJsonObject { put("functionDeclarations", toolFnDecls) })
                                    })
                                }
                            })
                        }.toString()
                        logger?.info("LiveDuplex", "onOpen -> setup (${spec.id}, ${spec.apiVersion}) voice=$voiceName persona=${personaText.length}c mem=${memTraces.size} tools=${toolFnDecls.size}")
                        webSocket.send(setup)
                        onStatus("Live : initialisation (${spec.id})...")
                        fallbackMicJob?.cancel()
                        fallbackMicJob = sessionScope?.launch {
                            delay(2500L)
                            if (sessionOpen.get() && setupCompleteReceived.compareAndSet(false, true)) {
                                logger?.info("LiveDuplex", "setupComplete non reçu sous 2.5s : démarrage micro")
                                onStatus("Live Duplex actif (${spec.id})")
                                startMicLoop(webSocket)
                            }
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleServerMessage(webSocket, text, spec.id, onStatus, onTranscript, onTurnComplete, onUserTranscript)
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        handleServerMessage(webSocket, bytes.utf8(), spec.id, onStatus, onTranscript, onTurnComplete, onUserTranscript)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        logger?.info("LiveDuplex", "onClosing code=$code reason=$reason")
                        runCatching { webSocket.close(code, reason) }
                        stop()
                        val detail = reason.takeIf { it.isNotBlank() }?.let { " ($code : $it)" } ?: " ($code)"
                        onStatus("Live fermé$detail")
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        val code = response?.code?.let { "HTTP $it — " }.orEmpty()
                        logger?.error("LiveDuplex", "onFailure : $code${t.message ?: "erreur"}", t)
                        stop()
                        onStatus("Live arrêté : $code${t.message ?: "erreur"}")
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        logger?.info("LiveDuplex", "onClosed code=$code reason=$reason")
                        stop()
                        val detail = reason.takeIf { it.isNotBlank() }?.let { " ($code : $it)" } ?: ""
                        onStatus("Live fermé$detail")
                    }
                }
            )
            true
        } catch (e: Exception) {
            starting.set(false)
            logger?.error("LiveDuplex", "Exception start()", e)
            runCatching { track?.stop(); track?.release() }; track = null
            throw e
        }
    }

    private fun handleServerMessage(
        webSocket: WebSocket,
        raw: String,
        modelId: String,
        onStatus: (String) -> Unit,
        onTranscript: (String) -> Unit,
        onTurnComplete: () -> Unit,
        onUserTranscript: (String) -> Unit
    ) {
        runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            root["error"]?.let { err ->
                val msg = err.toString().take(240)
                logger?.error("LiveDuplex", "Erreur serveur : $msg")
                onStatus("Live erreur : $msg")
                return
            }
            if (root.containsKey("setupComplete")) {
                logger?.info("LiveDuplex", "setupComplete reçu ($modelId)")
                onStatus("Live Duplex actif ($modelId) — Parle !")
                if (setupCompleteReceived.compareAndSet(false, true)) {
                    fallbackMicJob?.cancel()
                    startMicLoop(webSocket)
                }
                return
            }
            val calls = root["toolCall"]?.jsonObject?.get("functionCalls")?.jsonArray
            if (calls != null && calls.isNotEmpty()) {
                val reg = skillRegistryProvider?.invoke()
                val ctx = skillContextProvider?.invoke()
                if (reg != null && ctx != null) {
                    sessionScope?.launch {
                        val responses = buildJsonArray {
                            for (cEl in calls) {
                                val co = cEl.jsonObject
                                val callId = co["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                val name = co["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                val argsObj = co["args"]?.jsonObject
                                val queryArg = argsObj?.get("query")?.jsonPrimitive?.contentOrNull
                                    ?: argsObj?.values?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }
                                    ?: ""
                                logger?.info("LiveDuplex", "toolCall -> $name($queryArg)")
                                onStatus("Live → outil $name...")
                                val outStr = when (val res = runCatching { reg.executeSkillById(name, queryArg, ctx) }
                                    .getOrElse { SkillResult.Error(it.message ?: "Erreur outil") }) {
                                    is SkillResult.Markdown -> res.content.take(18_000)
                                    is SkillResult.Files -> "${res.message}\n${res.paths.joinToString("\n")}".take(4_000)
                                    is SkillResult.Error -> "Erreur : ${res.message}"
                                }
                                logger?.info("LiveDuplex", "toolResponse <- $name (${outStr.length}c)")
                                add(buildJsonObject {
                                    if (callId.isNotBlank()) put("id", callId)
                                    put("name", name)
                                    put("response", buildJsonObject { put("result", outStr) })
                                })
                            }
                        }
                        val payload = buildJsonObject {
                            put("toolResponse", buildJsonObject { put("functionResponses", responses) })
                        }.toString()
                        if (sessionOpen.get()) {
                            webSocket.send(payload)
                            onStatus("Live Duplex actif ($modelId) — Parle !")
                        }
                    }
                }
                return
            }

            val sc = root["serverContent"]?.jsonObject ?: return
            if (sc["interrupted"]?.jsonPrimitive?.booleanOrNull == true) {
                runCatching { track?.pause(); track?.flush(); track?.play() }
            }
            sc["inputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                ?.let(::cleanLiveChunk)?.takeIf { it.isNotBlank() }?.let { onUserTranscript(it) }
            sc["outputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                ?.let(::cleanLiveChunk)?.takeIf { it.isNotBlank() }?.let { onTranscript(it) }
            val parts = sc["modelTurn"]?.jsonObject?.get("parts")?.jsonArray.orEmpty()
            for (p in parts) {
                val po = p.jsonObject
                val isThought = po["thought"]?.jsonPrimitive?.booleanOrNull == true
                if (!isThought) {
                    po["text"]?.jsonPrimitive?.contentOrNull?.let(::cleanLiveChunk)?.takeIf { it.isNotBlank() }?.let { onTranscript(it) }
                }
                val inline = po["inlineData"]?.jsonObject
                val mime = inline?.get("mimeType")?.jsonPrimitive?.contentOrNull.orEmpty()
                val b64 = inline?.get("data")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (mime.startsWith("audio/pcm") && b64.isNotBlank()) {
                    val pcm = Base64.decode(b64, Base64.DEFAULT)
                    val durMs = ((pcm.size / 2L) * 1000L) / 24000L
                    val baseNow = maxOf(System.currentTimeMillis(), speakerActiveUntilMs.get())
                    speakerActiveUntilMs.set(baseNow + durMs + 650L)
                    track?.write(pcm, 0, pcm.size)
                }
            }
            if (sc["turnComplete"]?.jsonPrimitive?.booleanOrNull == true) {
                onTurnComplete()
            }
        }.onFailure { e ->
            logger?.error("LiveDuplex", "Erreur parsing message Live", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startMicLoop(socket: WebSocket) {
        audioJob?.cancel()
        audioJob = sessionScope?.launch {
            val inBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(2048)
            val rec = listOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            ).firstNotNullOfOrNull { source ->
                val candidate = runCatching {
                    AudioRecord(source, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, inBuf)
                }.getOrNull()
                if (candidate?.state == AudioRecord.STATE_INITIALIZED) {
                    logger?.info("LiveDuplex", "AudioRecord initialisé (source=$source)")
                    candidate
                } else {
                    candidate?.release()
                    null
                }
            } ?: run {
                logger?.error("LiveDuplex", "AudioRecord indisponible avec VOICE_RECOGNITION et VOICE_COMMUNICATION")
                return@launch
            }
            val aec = runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null }.getOrNull()
            val ns = runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null }.getOrNull()
            val agc = runCatching { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(rec.audioSessionId)?.apply { enabled = true } else null }.getOrNull()
            val buf = ByteArray(inBuf)
            runCatching { rec.startRecording() }
            try {
                while (sessionOpen.get() && isActive) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) {
                        if (System.currentTimeMillis() < speakerActiveUntilMs.get()) continue
                        val b64 = Base64.encodeToString(buf.copyOf(n), Base64.NO_WRAP)
                        val chunk = buildJsonObject {
                            put("realtimeInput", buildJsonObject {
                                put("audio", buildJsonObject {
                                    put("mimeType", "audio/pcm;rate=16000")
                                    put("data", b64)
                                })
                            })
                        }.toString()
                        if (!socket.send(chunk)) break
                    }
                }
            } finally {
                runCatching { aec?.release() }; runCatching { ns?.release() }; runCatching { agc?.release() }
                runCatching { rec.stop(); rec.release() }
            }
        }
    }

    fun stop() {
        sessionOpen.set(false)
        starting.set(false)
        setupCompleteReceived.set(false)
        fallbackMicJob?.cancel(); fallbackMicJob = null
        audioJob?.cancel(); audioJob = null
        sessionScope?.cancel(); sessionScope = null
        runCatching { ws?.close(1000, "bye") }; ws = null
        runCatching { track?.stop(); track?.release() }; track = null
    }
}
