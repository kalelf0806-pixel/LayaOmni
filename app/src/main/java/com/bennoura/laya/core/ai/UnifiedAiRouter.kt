package com.bennoura.laya.core.ai

import android.util.Base64
import com.bennoura.laya.core.db.AiModelStateEntity
import com.bennoura.laya.core.db.AiQuotaDao
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.LayaLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

enum class AiMode { FAST_ECONOMY, HIGH_QUALITY, OFFLINE_LOCAL }

data class ChatMessageTurn(val role: String, val text: String) // role = "user" | "model"
data class MultimodalMedia(val file: File, val mimeType: String)

@Serializable data class QuotaCallEntry(val ts: Long, val tokens: Int)
data class RouterResponse(val text: String, val modelUsed: String)

class UnifiedAiRouter(
    private val http: OkHttpClient,
    private val vault: SecretVault,
    private val quotaDao: AiQuotaDao,
    private val discovery: DynamicModelDiscovery,
    private val localGemma: LocalGemmaEngine,
    private val logger: LayaLogger? = null
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val pacificZone = ZoneId.of("America/Los_Angeles")
    private val callClient = http.newBuilder()
        .readTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(55, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    fun pacificDay(): String = ZonedDateTime.now(pacificZone).format(DateTimeFormatter.ISO_LOCAL_DATE)

    suspend fun generate(
        prompt: String,
        systemInstruction: String = "",
        mode: AiMode = AiMode.FAST_ECONOMY,
        jsonOutput: Boolean = false,
        temperature: Double = 0.2,
        allowLocalFallback: Boolean = true,
        history: List<ChatMessageTurn> = emptyList(),
        media: List<MultimodalMedia> = emptyList(),
        keepLocalConversation: Boolean = false,
        useGoogleSearch: Boolean = false,
        onProgress: ((String) -> Unit)? = null
    ): Result<RouterResponse> = withContext(Dispatchers.IO) {
        val globalMode = vault.getExecutionMode()
        if (mode == AiMode.OFFLINE_LOCAL || (allowLocalFallback && globalMode == ExecutionMode.LOCAL_ONLY)) {
            onProgress?.invoke("Pipeline Local Gemma 4...")
            return@withContext runLocal(systemInstruction, prompt, keepLocalConversation, media)
        }

        val apiKeys = vault.getGeminiApiKeys()
        if (apiKeys.isEmpty()) {
            return@withContext if (allowLocalFallback) {
                runLocal(systemInstruction, prompt, keepLocalConversation, media)
            } else {
                Result.failure(IllegalStateException("Aucune clé API Gemini configurée dans Système (mode cloud obligatoire pour cette tâche)."))
            }
        }

        val ptDay = pacificDay()
        quotaDao.purgeStaleDays(ptDay)

        // Decouverte 0-token puis entrelacement par cle (round-robin par rang de modele)
        val perKeyLists = apiKeys.mapIndexed { idx, key ->
            idx to discovery.discoverGeminiModels(key, preferQuality = (mode == AiMode.HIGH_QUALITY), forceRefresh = false)
        }
        val maxModels = perKeyLists.maxOfOrNull { it.second.size } ?: 0
        val candidates = buildList {
            for (mIdx in 0 until maxModels) {
                for ((kIdx, list) in perKeyLists) {
                    if (mIdx < list.size) add(Triple(kIdx, apiKeys[kIdx], list[mIdx]))
                }
            }
        }

        // Pre-encodage Base64 UNE SEULE FOIS avec etiquettes Image #N
        val encodedMedia = media.mapIndexedNotNull { idx, m ->
            if (m.file.exists() && m.file.length() <= 14_000_000L) {
                Triple("Image #${idx + 1} (${m.file.name}) :", m.mimeType, Base64.encodeToString(m.file.readBytes(), Base64.NO_WRAP))
            } else null
        }

        val deadlineMs = System.currentTimeMillis() + 95_000L
        var networkAttempts = 0
        var timeoutCount = 0
        var searchDisabledAfterFail = false
        val skipModelIdsThisCall = mutableSetOf<String>()
        var lastErr = "Quota atteint sur les clés disponibles."

        for ((keyIdx, apiKey, spec) in candidates) {
            if (networkAttempts >= 14 || timeoutCount >= 3 || System.currentTimeMillis() > deadlineMs) break
            if (spec.id in skipModelIdsThisCall) continue
            if (encodedMedia.isNotEmpty() && "gemma" in spec.id.lowercase()) continue

            val keyHash = sha8(apiKey)
            val stateKey = "$keyHash|${spec.id}"
            val st = quotaDao.getState(stateKey) ?: AiModelStateEntity(stateKey, ptDay)
            val now = System.currentTimeMillis()
            if (st.dailyBlocked || st.dailyCount >= spec.rpdLimit || st.cooldownUntilMs > now) continue

            val hist = runCatching { json.decodeFromString<List<QuotaCallEntry>>(st.minuteCallsJson) }
                .getOrDefault(emptyList()).filter { now - it.ts < 60_500L }

            val estInputTokens = (prompt.length + systemInstruction.length + history.sumOf { it.text.length }) / 3 + encodedMedia.size * 512
            if (estInputTokens > spec.inputLimit) continue
            if (hist.size >= spec.rpmLimit || hist.sumOf { it.tokens } + estInputTokens + 1024 > spec.tpmLimit) continue

            val lastCall = hist.lastOrNull()
            if (lastCall != null) {
                val waitMs = (lastCall.ts + spec.minGapMs) - now
                if (waitMs > 0L) delay(waitMs.coerceAtMost(8_000L))
            }

            val canSearch = useGoogleSearch && !searchDisabledAfterFail && !jsonOutput && spec.apiVersion == "v1beta" && "gemma" !in spec.id.lowercase()
            fun execGemini(withSearch: Boolean): Result<Pair<Int, String>> {
                val pl = buildGeminiPayload(systemInstruction, history, prompt, encodedMedia, temperature, spec.outputLimit, jsonOutput, withSearch)
                val rq = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent")
                    .addHeader("x-goog-api-key", apiKey)
                    .post(pl.toRequestBody("application/json".toMediaType())).build()
                return runCatching { callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() } }
            }

            networkAttempts++
            val searchTag = if (canSearch) " + Web" else ""
            onProgress?.invoke("Cloud ${spec.id} [Clé #${keyIdx + 1} • in:${spec.inputLimit / 1000}k]$searchTag...")

            var outcome = execGemini(canSearch)
            if (outcome.isFailure && canSearch) {
                searchDisabledAfterFail = true
                onProgress?.invoke("Repli rapide sans Web sur ${spec.id}...")
                outcome = execGemini(false)
            }
            if (outcome.isFailure) {
                timeoutCount++
                val ex = outcome.exceptionOrNull()
                lastErr = "Réseau/Timeout (${spec.id}) : ${ex?.message}"
                logger?.error("CloudRouter", lastErr, ex)
                quotaDao.upsert(st.copy(cooldownUntilMs = System.currentTimeMillis() + 30_000L))
                continue
            }
            var (code, rawBody) = outcome.getOrThrow()
            if (code == 400 && canSearch) {
                searchDisabledAfterFail = true
                outcome = execGemini(false)
                if (outcome.isSuccess) {
                    val pair = outcome.getOrThrow()
                    code = pair.first; rawBody = pair.second
                }
            }
            when {
                code == 200 -> {
                    val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                    val text = root?.get("candidates")?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                        ?.mapNotNull { part ->
                            val obj = part.jsonObject
                            if (obj["thought"]?.jsonPrimitive?.booleanOrNull == true) null else obj["text"]?.jsonPrimitive?.contentOrNull
                        }?.joinToString("")?.trim().orEmpty()
                    val clean = if (jsonOutput) text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim() else text
                    if (clean.isNotBlank()) {
                        val totalTok = root?.get("usageMetadata")?.jsonObject?.get("totalTokenCount")?.jsonPrimitive?.intOrNull ?: (estInputTokens + 512)
                        quotaDao.upsert(st.copy(pacificDay = ptDay, dailyCount = st.dailyCount + 1, cooldownUntilMs = 0L, minuteCallsJson = json.encodeToString(hist + QuotaCallEntry(System.currentTimeMillis(), totalTok))))
                        val keyTag = if (apiKeys.size > 1) " [Clé #${keyIdx + 1}]" else ""
                        return@withContext Result.success(RouterResponse(clean, "${spec.id}$keyTag"))
                    } else {
                        lastErr = "Réponse vide (${spec.id})"
                        logger?.info("CloudRouter", lastErr)
                        quotaDao.upsert(st.copy(cooldownUntilMs = System.currentTimeMillis() + 25_000L))
                    }
                }
                code == 400 -> {
                    lastErr = "HTTP 400 (${spec.id}) : ${rawBody.take(140)}"
                    logger?.info("CloudRouter", lastErr)
                    skipModelIdsThisCall += spec.id
                    quotaDao.upsert(st.copy(cooldownUntilMs = System.currentTimeMillis() + 20_000L))
                }
                code in listOf(403, 404) -> {
                    lastErr = "HTTP $code (${spec.id}) : ${rawBody.take(140)}"
                    logger?.info("CloudRouter", lastErr)
                    skipModelIdsThisCall += spec.id
                    quotaDao.upsert(st.copy(dailyBlocked = true))
                }
                code == 429 -> {
                    lastErr = "HTTP 429 (${spec.id}) : ${rawBody.take(140)}"
                    logger?.info("CloudRouter", lastErr)
                    val low = rawBody.lowercase()
                    val isDay = "limit: 0" in low || "perday" in low || "generaterequestsperday" in low
                    if ("limit: 0" in low) skipModelIdsThisCall += spec.id
                    quotaDao.upsert(if (isDay) st.copy(dailyBlocked = true) else st.copy(cooldownUntilMs = System.currentTimeMillis() + 65_000L))
                }
                else -> {
                    lastErr = "HTTP $code (${spec.id}) : ${rawBody.take(140)}"
                    logger?.info("CloudRouter", lastErr)
                    quotaDao.upsert(st.copy(cooldownUntilMs = System.currentTimeMillis() + 90_000L))
                }
            }
        }

        if (allowLocalFallback) {
            onProgress?.invoke("Repli local Gemma 4...")
            return@withContext runLocal(systemInstruction, prompt, keepLocalConversation, media)
        }
        Result.failure(IllegalStateException("Échec Gemini (${apiKeys.size} clés) : $lastErr"))
    }

    private suspend fun runLocal(sys: String, prompt: String, keepConv: Boolean, media: List<MultimodalMedia>): Result<RouterResponse> {
        val localAtts = media.mapNotNull { m ->
            when {
                m.mimeType.startsWith("image/") -> LocalAttachment(m.file.absolutePath, AttachmentKind.IMAGE)
                m.mimeType.startsWith("audio/") -> LocalAttachment(m.file.absolutePath, AttachmentKind.AUDIO)
                else -> null
            }
        }
        return localGemma.generate(sys, prompt, keepConversation = keepConv, attachments = localAtts).map {
            val warn = if (it.thermalWarning) " [Surchauffe -> déchargé]" else ""
            RouterResponse(it.text, "gemma-4 [${it.backendUsed}]$warn")
        }
    }

    private fun buildGeminiPayload(
        sys: String, history: List<ChatMessageTurn>, prompt: String,
        encodedMedia: List<Triple<String, String, String>>, temp: Double, maxOut: Int, jsonOut: Boolean, withSearch: Boolean = false
    ): String = buildJsonObject {
        if (sys.isNotBlank()) {
            put("systemInstruction", buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", sys) }) }) })
        }
        put("contents", buildJsonArray {
            history.takeLast(14).forEach { turn ->
                add(buildJsonObject {
                    put("role", turn.role)
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", turn.text) }) })
                })
            }
            add(buildJsonObject {
                put("role", "user")
                put("parts", buildJsonArray {
                    encodedMedia.forEach { (label, mime, b64) ->
                        add(buildJsonObject { put("text", label) })
                        add(buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", mime)
                                put("data", b64)
                            })
                        })
                    }
                    add(buildJsonObject { put("text", prompt) })
                })
            })
        })
        if (withSearch && !jsonOut) {
            put("tools", buildJsonArray { add(buildJsonObject { put("google_search", buildJsonObject {}) }) })
        }
        put("generationConfig", buildJsonObject {
            put("temperature", temp)
            put("maxOutputTokens", maxOut)
            if (jsonOut) put("responseMimeType", "application/json")
        })
    }.toString()

    fun keyHash8(apiKey: String): String = sha8(apiKey)
    private fun sha8(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(8)
}
