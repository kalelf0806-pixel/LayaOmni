package com.bennoura.laya.core.ai

import com.bennoura.laya.core.db.AiModelStateEntity
import com.bennoura.laya.core.db.AiQuotaDao
import com.bennoura.laya.core.security.SecretVault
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
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

enum class AiMode { FAST_ECONOMY, HIGH_QUALITY, OFFLINE_LOCAL }

@Serializable
data class QuotaCallEntry(val ts: Long, val tokens: Int)

data class RouterResponse(val text: String, val modelUsed: String)

class UnifiedAiRouter(
    private val http: OkHttpClient,
    private val vault: SecretVault,
    private val quotaDao: AiQuotaDao,
    private val discovery: DynamicModelDiscovery,
    private val localGemma: LocalGemmaEngine
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val pacificZone = ZoneId.of("America/Los_Angeles")

    fun pacificDay(): String = ZonedDateTime.now(pacificZone).format(DateTimeFormatter.ISO_LOCAL_DATE)

    suspend fun generate(
        prompt: String,
        systemInstruction: String = "",
        mode: AiMode = AiMode.FAST_ECONOMY,
        jsonOutput: Boolean = false,
        temperature: Double = 0.2,
        allowLocalFallback: Boolean = true
    ): Result<RouterResponse> = withContext(Dispatchers.IO) {
        if (mode == AiMode.OFFLINE_LOCAL) {
            return@withContext localGemma.generate(systemInstruction, prompt)
                .map { RouterResponse(it, "gemma-4-local") }
        }

        val apiKey = vault.getGeminiApiKey()?.trim().orEmpty()
        if (apiKey.isNotBlank()) {
            val ptDay = pacificDay()
            quotaDao.purgeStaleDays(ptDay)

            val cascade = discovery.discoverGeminiModels(
                apiKey = apiKey,
                preferQuality = (mode == AiMode.HIGH_QUALITY)
            )

            for (spec in cascade) {
                val st = quotaDao.getState(spec.id) ?: AiModelStateEntity(spec.id, ptDay)
                val now = System.currentTimeMillis()
                if (st.dailyBlocked || st.dailyCount >= spec.rpdLimit) continue
                if (st.cooldownUntilMs > now) continue

                val hist = runCatching { json.decodeFromString<List<QuotaCallEntry>>(st.minuteCallsJson) }
                    .getOrDefault(emptyList())
                    .filter { now - it.ts < 60_500L }

                val estTokens = (prompt.length + systemInstruction.length) / 3 + 1024
                if (hist.size >= spec.rpmLimit || hist.sumOf { it.tokens } + estTokens > spec.tpmLimit) continue

                val lastCall = hist.lastOrNull()
                if (lastCall != null) {
                    val waitMs = (lastCall.ts + spec.minGapMs) - now
                    if (waitMs > 3_000L) continue
                    if (waitMs > 0L) delay(waitMs)
                }

                val payload = buildJsonObject {
                    if (systemInstruction.isNotBlank()) {
                        put("systemInstruction", buildJsonObject {
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", systemInstruction) }) })
                        })
                    }
                    put("contents", buildJsonArray {
                        add(buildJsonObject {
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", prompt) }) })
                        })
                    })
                    put("generationConfig", buildJsonObject {
                        put("temperature", temperature)
                        put("maxOutputTokens", spec.outputLimit)
                        if (jsonOutput) put("responseMimeType", "application/json")
                    })
                }.toString()

                val req = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent")
                    .addHeader("x-goog-api-key", apiKey)
                    .post(payload.toRequestBody("application/json".toMediaType()))
                    .build()

                val outcome = runCatching {
                    http.newCall(req).execute().use { resp -> resp.code to resp.body?.string().orEmpty() }
                }

                if (outcome.isFailure) {
                    quotaDao.upsert(st.copy(cooldownUntilMs = System.currentTimeMillis() + 60_000L))
                    continue
                }

                val (code, rawBody) = outcome.getOrThrow()
                when {
                    code == 200 -> {
                        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                        val text = root?.get("candidates")?.jsonArray?.firstOrNull()?.jsonObject
                            ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                            ?.mapNotNull { part ->
                                val obj = part.jsonObject
                                if (obj["thought"]?.jsonPrimitive?.booleanOrNull == true) null
                                else obj["text"]?.jsonPrimitive?.contentOrNull
                            }?.joinToString("")?.trim().orEmpty()

                        val cleanText = if (jsonOutput) {
                            text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                        } else text

                        if (cleanText.isNotBlank()) {
                            val totalTok = root?.get("usageMetadata")?.jsonObject
                                ?.get("totalTokenCount")?.jsonPrimitive?.intOrNull ?: estTokens
                            val updatedHist = hist + QuotaCallEntry(System.currentTimeMillis(), totalTok)
                            quotaDao.upsert(
                                st.copy(
                                    pacificDay = ptDay,
                                    dailyCount = st.dailyCount + 1,
                                    cooldownUntilMs = 0L,
                                    minuteCallsJson = json.encodeToString(updatedHist)
                                )
                            )
                            return@withContext Result.success(RouterResponse(cleanText, spec.id))
                        } else {
                            quotaDao.upsert(st.copy(cooldownUntilMs = System.currentTimeMillis() + 25_000L))
                        }
                    }
                    code in listOf(400, 403, 404) -> {
                        quotaDao.upsert(st.copy(dailyBlocked = true))
                    }
                    code == 429 -> {
                        val low = rawBody.lowercase()
                        val isDay = "limit: 0" in low || "perday" in low || "generaterequestsperday" in low
                        quotaDao.upsert(
                            if (isDay) st.copy(dailyBlocked = true)
                            else st.copy(cooldownUntilMs = System.currentTimeMillis() + 65_000L)
                        )
                    }
                    else -> {
                        quotaDao.upsert(st.copy(cooldownUntilMs = System.currentTimeMillis() + 90_000L))
                    }
                }
            }
        }

        if (allowLocalFallback) {
            return@withContext localGemma.generate(systemInstruction, prompt)
                .map { RouterResponse(it, "gemma-4-local") }
        }
        Result.failure(IllegalStateException("Aucun modèle Gemini ou local disponible."))
    }
}
