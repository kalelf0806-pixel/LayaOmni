package com.bennoura.laya.core.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.LayaLogger
import com.bennoura.laya.core.storage.StorageGuard
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class GeminiTtsEngine(
    private val secretVault: SecretVault,
    private val storageGuard: StorageGuard,
    private val logger: LayaLogger
) {
    @Volatile private var activeTrack: AudioTrack? = null

    fun stop() {
        runCatching {
            activeTrack?.stop()
            activeTrack?.release()
        }
        activeTrack = null
    }

    suspend fun speakCloud(
        text: String,
        voiceName: String = "Charon",
        discoveredModels: List<String> = emptyList()
    ): Boolean = withContext(Dispatchers.IO) {
        val keys = secretVault.collectGeminiKeys(storageGuard.rootDir())
        if (keys.isEmpty()) return@withContext false
        val apiKey = keys.first()
        val clean = text
            .replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), " Bloc de code affiché à l'écran. ")
            .replace(Regex("[#*`_>|\\[\\]]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(1800)
        if (clean.isBlank()) return@withContext false

        val pcmBytes = tryInteractionsTts(apiKey, clean, voiceName)
            ?: tryGenerateContentTts(apiKey, clean, voiceName, discoveredModels)
            ?: return@withContext false

        playPcm24k(pcmBytes)
        true
    }

    private fun tryInteractionsTts(apiKey: String, text: String, voiceName: String): ByteArray? {
        val host = "https://generativelanguage." + "googleapis.com"
        for (model in listOf("gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts")) {
            val res = runCatching {
                val url = URL("$host/v1beta/interactions")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 20000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("x-goog-api-key", apiKey)
                }
                val payload = JSONObject()
                    .put("model", model)
                    .put("input", JSONArray().put(
                        JSONObject()
                            .put("type", "text")
                            .put("text", text)
                            .put("annotations", JSONArray().put(
                                JSONObject()
                                    .put("type", "speech_metadata")
                                    .put("style", "clair, naturel, posé, prononciation française soignée")
                            ))
                    ))
                    .put("response_format", JSONObject().put("type", "audio"))
                    .put("generation_config", JSONObject().put(
                        "speech_config", JSONArray().put(JSONObject().put("voice", voiceName))
                    ))
                conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode in 200..299) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val b64 = json.optJSONObject("output_audio")?.optString("data").orEmpty()
                    if (b64.isNotBlank()) Base64.decode(b64, Base64.DEFAULT) else null
                } else null
            }.getOrNull()
            if (res != null && res.isNotEmpty()) {
                logger.info("GeminiTTS", "Synthèse $model réussie (${res.size} octets)")
                return res
            }
        }
        return null
    }

    private fun tryGenerateContentTts(
        apiKey: String,
        text: String,
        voiceName: String,
        discoveredModels: List<String>
    ): ByteArray? {
        val host = "https://generativelanguage." + "googleapis.com"
        val candidates = (discoveredModels + listOf("gemini-2.5-flash-preview-tts", "gemini-2.5-pro-preview-tts")).distinct()
        for (mId in candidates) {
            val res = runCatching {
                val url = URL("$host/v1beta/models/$mId:generateContent")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 20000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("x-goog-api-key", apiKey)
                }
                val payload = JSONObject()
                    .put("contents", JSONArray().put(
                        JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))
                    ))
                    .put("generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", JSONObject().put(
                            "voiceConfig", JSONObject().put(
                                "prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName)
                            )
                        ))
                    )
                conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode in 200..299) {
                    val json = JSONObject(conn.inputStream.bufferedReader().readText())
                    val parts = json.optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")
                    var audioB64 = ""
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data").orEmpty()
                            if (data.isNotBlank()) {
                                audioB64 = data
                                break
                            }
                        }
                    }
                    if (audioB64.isNotBlank()) Base64.decode(audioB64, Base64.DEFAULT) else null
                } else {
                    logger.error("GeminiTTS", "HTTP ${conn.responseCode} sur $mId")
                    null
                }
            }.getOrNull()
            if (res != null && res.isNotEmpty()) {
                logger.info("GeminiTTS", "Audio studio $mId (${res.size} octets)")
                return res
            }
        }
        return null
    }

    private fun playPcm24k(raw: ByteArray) {
        stop()
        val pcm = if (raw.size > 44 && raw[0] == 'R'.code.toByte() && raw[1] == 'I'.code.toByte()) {
            raw.copyOfRange(44, raw.size)
        } else {
            raw
        }
        if (pcm.isEmpty()) return
        val minBuf = AudioTrack.getMinBufferSize(
            24000,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(24000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, pcm.size))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        activeTrack = track
        track.write(pcm, 0, pcm.size)
        track.play()
        val durationMs = ((pcm.size / 2.0) / 24000.0 * 1000.0).toLong().coerceIn(200L, 120_000L)
        Thread.sleep(durationMs + 150L)
        stop()
    }
}
