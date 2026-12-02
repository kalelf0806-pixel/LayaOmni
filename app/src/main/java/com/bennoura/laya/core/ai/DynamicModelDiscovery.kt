package com.bennoura.laya.core.ai

import com.bennoura.laya.core.db.AiModelStateEntity
import com.bennoura.laya.core.db.AiQuotaDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class ProviderKind { GEMINI, OPENAI_COMPAT, LOCAL_LITERT }
enum class ModelNature { TEXT_CHAT, IMAGE_GEN, TTS_AUDIO, MUSIC_AUDIO, LIVE_BIDI, VIDEO_GEN, SPECIALIZED }

data class DiscoveredModel(
    val id: String,
    val displayName: String,
    val provider: ProviderKind,
    val apiVersion: String,
    val inputLimit: Int,
    val outputLimit: Int,
    val rpmLimit: Int,
    val tpmLimit: Int,
    val rpdLimit: Int,
    val minGapMs: Long,
    val dynamicScore: Double,
    val nature: ModelNature = ModelNature.TEXT_CHAT,
    val supportsThinking: Boolean = false
)

class DynamicModelDiscovery(private val http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }
    private val versionRegex = Regex("""(\d+(?:\.\d+)?)""")
    private val probeClient = http.newBuilder().readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()

    @Volatile private var cacheByKey = mutableMapOf<String, Pair<Long, List<DiscoveredModel>>>()
    @Volatile var liveAudioModels: List<String> = emptyList()
        private set

    // Memoire dynamique du jour : modeles ayant deja repondu 200 OK aujourd'hui
    private val verifiedToday = ConcurrentHashMap<String, Boolean>()

    fun markModelHealthy(modelId: String) {
        verifiedToday[modelId] = true
    }

    fun isModelVerifiedHealthy(modelId: String): Boolean = verifiedToday[modelId] == true

    private fun classifyNature(id: String, desc: String, methods: List<String>): ModelNature {
        val low = "$id $desc".lowercase()
        return when {
            "bidiGenerateContent" in methods && "generateContent" !in methods -> ModelNature.LIVE_BIDI
            "-tts" in id.lowercase() || "text-to-speech" in low -> ModelNature.TTS_AUDIO
            "lyria" in id.lowercase() -> ModelNature.MUSIC_AUDIO
            "veo" in id.lowercase() || "predictLongRunning" in methods -> ModelNature.VIDEO_GEN
            "-image" in id.lowercase() || "imagen" in id.lowercase() || "nano-banana" in id.lowercase() -> ModelNature.IMAGE_GEN
            Regex("(embedding|aqa|robotics|computer-use|customtools|antigravity|deep-research|transcribe)", RegexOption.IGNORE_CASE).containsMatchIn(id) -> ModelNature.SPECIALIZED
            "generateContent" in methods -> ModelNature.TEXT_CHAT
            else -> ModelNature.SPECIALIZED
        }
    }

    private fun isStandardTierName(id: String): Boolean {
        val low = id.lowercase()
        return "flash" in low || "pro" in low || "gemma" in low
    }

    suspend fun discoverAllModels(
        apiKey: String,
        forceRefresh: Boolean = false
    ): List<DiscoveredModel> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        val cached = cacheByKey[apiKey]
        if (!forceRefresh && cached != null && (now - cached.first) < 1_800_000L && cached.second.isNotEmpty()) {
            return@withContext cached.second
        }

        val byId = linkedMapOf<String, DiscoveredModel>()
        val foundLive = linkedSetOf<String>()
        for (ver in listOf("v1beta", "v1")) {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/$ver/models?pageSize=200")
                .addHeader("x-goog-api-key", apiKey.trim())
                .build()

            val body = runCatching {
                http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
            }.getOrNull() ?: continue

            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: continue
            for (el in root["models"]?.jsonArray.orEmpty()) {
                val obj = el.jsonObject
                val methods = obj["supportedGenerationMethods"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                val id = obj["name"]?.jsonPrimitive?.content?.removePrefix("models/")?.trim().orEmpty()
                if (id.isBlank()) continue
                if ("bidiGenerateContent" in methods) foundLive += id
                if ("generateContent" !in methods) continue

                val disp = obj["displayName"]?.jsonPrimitive?.content.orEmpty()
                val desc = obj["description"]?.jsonPrimitive?.content.orEmpty()
                val inTok = obj["inputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0
                val outTok = obj["outputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0
                val thinking = obj["thinking"]?.jsonPrimitive?.booleanOrNull == true
                val nature = classifyNature(id, desc, methods)

                if (nature == ModelNature.TEXT_CHAT && (inTok < 8_000 || outTok < 2_048)) continue

                if (id !in byId) {
                    val low = id.lowercase()
                    val isLite = "lite" in low
                    val isGemma = "gemma" in low
                    byId[id] = DiscoveredModel(
                        id = id,
                        displayName = disp.ifBlank { id },
                        provider = ProviderKind.GEMINI,
                        apiVersion = ver,
                        inputLimit = inTok,
                        outputLimit = outTok.coerceAtMost(65_536),
                        rpmLimit = if (isGemma) 25 else if (isLite) 14 else 4,
                        tpmLimit = if (isGemma) 14_000 else 220_000,
                        rpdLimit = if (isGemma) 14_000 else if (isLite) 480 else 20,
                        minGapMs = if (isGemma || isLite) 4_000L else 11_000L,
                        dynamicScore = 0.0,
                        nature = nature,
                        supportsThinking = thinking
                    )
                }
            }
        }

        if (foundLive.isNotEmpty()) liveAudioModels = foundLive.toList()
        val discovered = byId.values.toList()
        if (discovered.isNotEmpty()) cacheByKey[apiKey] = now to discovered
        discovered
    }

    suspend fun discoverGeminiModels(
        apiKey: String,
        preferQuality: Boolean,
        forceRefresh: Boolean = false
    ): List<DiscoveredModel> {
        val all = discoverAllModels(apiKey, forceRefresh)
        return sortTextModels(all.filter { it.nature == ModelNature.TEXT_CHAT }, preferQuality)
    }

    suspend fun discoverByNature(
        apiKey: String,
        nature: ModelNature,
        forceRefresh: Boolean = false
    ): List<DiscoveredModel> {
        val all = discoverAllModels(apiKey, forceRefresh).filter { it.nature == nature }
        return if (nature == ModelNature.TEXT_CHAT) sortTextModels(all, preferQuality = false)
        else all.sortedByDescending {
            (if (isModelVerifiedHealthy(it.id)) 500.0 else 0.0) +
                (versionRegex.find(it.id.lowercase())?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0) -
                (if ("preview" in it.id.lowercase()) 0.3 else 0.0)
        }
    }

    /**
     * Sonde rapide 1-token en parallele pour decouvrir dynamiquement quels modeles
     * sont reellement ouverts (200 OK) vs deprecies (404) vs quota 0 (429) aujourd'hui.
     */
    suspend fun probeKeyModelsLive(
        apiKey: String,
        keyHash: String,
        ptDay: String,
        quotaDao: AiQuotaDao
    ): String = withContext(Dispatchers.IO) {
        val all = discoverAllModels(apiKey, forceRefresh = true)
        val targets = all.filter { it.nature in setOf(ModelNature.TEXT_CHAT, ModelNature.IMAGE_GEN, ModelNature.TTS_AUDIO) }
        val payloadText = """{"contents":[{"role":"user","parts":[{"text":"ok"}]}],"generationConfig":{"maxOutputTokens":4}}"""
        val payloadImg = """{"contents":[{"role":"user","parts":[{"text":"tiny dot"}]}],"generationConfig":{"responseModalities":["IMAGE","TEXT"]}}"""
        val payloadTts = """{"contents":[{"role":"user","parts":[{"text":"ok"}]}],"generationConfig":{"responseModalities":["AUDIO"]}}"""

        val results = coroutineScope {
            targets.map { spec ->
                async {
                    val pl = when (spec.nature) {
                        ModelNature.IMAGE_GEN -> payloadImg
                        ModelNature.TTS_AUDIO -> payloadTts
                        else -> payloadText
                    }
                    val req = Request.Builder()
                        .url("https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent")
                        .addHeader("x-goog-api-key", apiKey)
                        .post(pl.toRequestBody("application/json".toMediaType()))
                        .build()

                    val outcome = runCatching {
                        probeClient.newCall(req).execute().use { it.code to it.body?.string().orEmpty() }
                    }
                    val stateKey = "$keyHash|${spec.id}"
                    val cur = quotaDao.getState(stateKey) ?: AiModelStateEntity(stateKey, ptDay)
                    if (outcome.isFailure) {
                        "${spec.id} [${spec.nature.name}] -> TIMEOUT"
                    } else {
                        val (code, body) = outcome.getOrThrow()
                        when {
                            code == 200 -> {
                                verifiedToday[spec.id] = true
                                quotaDao.upsert(cur.copy(pacificDay = ptDay, dailyBlocked = false, cooldownUntilMs = 0L))
                                "✅ ${spec.id} [${spec.nature.name}] (in:${spec.inputLimit / 1000}k)"
                            }
                            code == 404 || (code == 429 && ("limit: 0" in body.lowercase() || "check your plan" in body.lowercase())) -> {
                                quotaDao.upsert(cur.copy(pacificDay = ptDay, dailyBlocked = true))
                                "❌ ${spec.id} (HTTP $code)"
                            }
                            code == 503 -> {
                                quotaDao.upsert(cur.copy(pacificDay = ptDay, dailyBlocked = false, cooldownUntilMs = System.currentTimeMillis() + 45_000L))
                                "⏳ ${spec.id} (503 Surcharge)"
                            }
                            else -> "⚠️ ${spec.id} (HTTP $code)"
                        }
                    }
                }
            }.awaitAll()
        }
        results.joinToString("\n")
    }

    suspend fun discoverOpenAiCompatModels(baseUrl: String, apiKey: String?): List<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext emptyList()
        val reqB = Request.Builder().url("${baseUrl.trimEnd('/')}/models")
        if (!apiKey.isNullOrBlank()) reqB.addHeader("Authorization", "Bearer ${apiKey.trim()}")
        val raw = runCatching { http.newCall(reqB.build()).execute().use { if (it.isSuccessful) it.body?.string() else null } }.getOrNull() ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return@withContext emptyList()
        root["data"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }.sorted()
    }

    fun discoverLocalModels(searchRoot: File): List<File> {
        if (!searchRoot.exists()) return emptyList()
        return searchRoot.walkTopDown().maxDepth(4)
            .filter { it.isFile && (it.extension.equals("litertlm", true) || it.extension.equals("task", true)) }
            .sortedByDescending { it.length() }.toList()
    }

    private fun sortTextModels(models: List<DiscoveredModel>, preferQuality: Boolean): List<DiscoveredModel> {
        return models.map { m ->
            val low = m.id.lowercase()
            val isLite = "lite" in low
            val isGemma = "gemma" in low
            val isStandard = isStandardTierName(low)
            val isLatestAlias = low.endsWith("-latest")
            val verNum = versionRegex.find(low)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val healthyBonus = if (isModelVerifiedHealthy(m.id)) 500.0 else 0.0
            val tier = when {
                isGemma -> 20.0
                !isStandard -> 40.0 // Noms de code experimentaux (-argon, -hydrogen...) en reserve
                preferQuality -> if (!isLite) 120.0 else 95.0
                else -> if (isLite) 120.0 else 90.0
            }
            val latestBonus = if (isLatestAlias) 1.5 else 0.0
            val previewPen = if ("preview" in low || "exp" in low) -0.4 else 0.0
            val v1b = if (m.apiVersion == "v1beta") 0.1 else 0.0
            m.copy(dynamicScore = healthyBonus + tier + verNum + latestBonus + previewPen + v1b)
        }.sortedByDescending { it.dynamicScore }
    }
}
