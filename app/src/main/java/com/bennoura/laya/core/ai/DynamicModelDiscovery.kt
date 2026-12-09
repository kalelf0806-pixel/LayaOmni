package com.bennoura.laya.core.ai

import com.bennoura.laya.core.db.AiModelStateEntity
import com.bennoura.laya.core.db.AiQuotaDao
import com.bennoura.laya.core.storage.StorageGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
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
enum class ModelNature { DECISION, TEXT_CHAT, IMAGE_GEN, TTS_AUDIO, MUSIC_AUDIO, LIVE_BIDI, VIDEO_GEN, EMBEDDING, SPECIALIZED }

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
    val supportsThinking: Boolean = false,
    val supportedMethods: List<String> = emptyList()
)

@Serializable
data class MarkovPairStats(
    val successes: Int = 0,
    val failures: Int = 0,
    val lastLatencyMs: Long = 1200L,
    val lastSuccessMs: Long = 0L,
    val lastFailureMs: Long = 0L,
    val lastHttpCode: Int = 0
) {
    fun reliabilityProb(nowMs: Long = System.currentTimeMillis()): Double {
        val effFail = if (lastFailureMs > 0L && (nowMs - lastFailureMs) > 180_000L) (failures / 3) else failures
        return (successes + 1.0) / (successes + effFail + 2.0)
    }

    fun markovScore(nowMs: Long = System.currentTimeMillis()): Double {
        val p = reliabilityProb(nowMs)
        val speedBonus = (6_000.0 - lastLatencyMs.coerceIn(150L, 6_000L)) / 40.0
        val recentFailPenalty = if (lastFailureMs > lastSuccessMs && (nowMs - lastFailureMs) < 90_000L) -500.0 else 0.0
        val verifiedBonus = if (successes > 0 && lastHttpCode == 200) 400.0 else 0.0
        return (p * 1200.0) + speedBonus + verifiedBonus + recentFailPenalty
    }
}

class DynamicModelDiscovery(
    private val http: OkHttpClient,
    private val storageGuard: StorageGuard? = null
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val versionRegex = Regex("""(\d+(?:\.\d+)?)""")
    private val probeClient = http.newBuilder().readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()

    private val cacheByKey = ConcurrentHashMap<String, Pair<Long, List<DiscoveredModel>>>()
    private val openAiCache = ConcurrentHashMap<String, Pair<Long, List<DiscoveredModel>>>()
    @Volatile var liveAudioModels: List<String> = emptyList()
        private set
    @Volatile var activeApiVersions: List<String> = listOf("v1alpha", "v1beta", "v1")
        private set
    @Volatile var decisionEndpointPathByVer: Map<String, String> = emptyMap()
        private set
    @Volatile private var lastVersionScanMs: Long = 0L

    private val markovStats = ConcurrentHashMap<String, MarkovPairStats>()
    private val markovFile: File by lazy {
        val dir = storageGuard?.memoireDir ?: File("/storage/emulated/0/Download/LayaOmni/Memoire").apply { mkdirs() }
        File(dir, "markov_health.json")
    }
    @Volatile private var lastMarkovRefreshMs: Long = 0L

    init {
        runCatching {
            if (markovFile.exists()) {
                lastMarkovRefreshMs = markovFile.lastModified()
                val raw = markovFile.readText(Charsets.UTF_8)
                runCatching {
                    val map = json.decodeFromString<Map<String, MarkovPairStats>>(raw)
                    markovStats.putAll(map)
                }.onFailure {
                    val obj = json.parseToJsonElement(raw).jsonObject
                    obj.forEach { (k, v) ->
                        v.jsonPrimitive.booleanOrNull?.let { ok ->
                            markovStats[k] = if (ok) MarkovPairStats(successes = 1, lastHttpCode = 200) else MarkovPairStats(failures = 1)
                        }
                    }
                }
            }
        }
    }

    fun isMarkovStale(maxAgeMs: Long = 900_000L): Boolean =
        markovStats.isEmpty() || (System.currentTimeMillis() - lastMarkovRefreshMs) > maxAgeMs

    fun invalidateAllCaches() {
        cacheByKey.clear()
        openAiCache.clear()
        lastVersionScanMs = 0L
        lastMarkovRefreshMs = 0L
    }

    fun recordOutcome(keyHash: String, modelId: String, success: Boolean, latencyMs: Long = 1000L, httpCode: Int = if (success) 200 else 500) {
        val k = "$keyHash|$modelId"
        val now = System.currentTimeMillis()
        val prev = markovStats[k] ?: MarkovPairStats()
        val next = if (success) {
            prev.copy(
                successes = (prev.successes + 1).coerceAtMost(500),
                lastLatencyMs = if (prev.successes == 0) latencyMs else ((prev.lastLatencyMs * 2 + latencyMs) / 3),
                lastSuccessMs = now,
                lastHttpCode = httpCode
            )
        } else {
            prev.copy(
                failures = (prev.failures + 1).coerceAtMost(200),
                lastFailureMs = now,
                lastHttpCode = httpCode
            )
        }
        markovStats[k] = next
        persistMarkovAsync()
    }

    fun setPairHealth(keyHash: String, modelId: String, healthy: Boolean) =
        recordOutcome(keyHash, modelId, success = healthy, latencyMs = 900L, httpCode = if (healthy) 200 else 503)

    fun getMarkovStats(keyHash: String, modelId: String): MarkovPairStats? = markovStats["$keyHash|$modelId"]

    fun getPairHealth(keyHash: String, modelId: String): Boolean? {
        val st = markovStats["$keyHash|$modelId"] ?: return null
        if (st.lastSuccessMs == 0L && st.lastFailureMs == 0L) return st.successes > st.failures
        return st.lastSuccessMs >= st.lastFailureMs || (System.currentTimeMillis() - st.lastFailureMs) > 180_000L
    }

    fun isModelVerifiedHealthy(modelId: String): Boolean =
        markovStats.entries.any { it.key.endsWith("|$modelId") && it.value.successes > 0 && it.value.lastSuccessMs >= it.value.lastFailureMs }

    fun clearHealthCache() {
        markovStats.clear()
        runCatching { markovFile.delete() }
    }

    private fun persistMarkovAsync() {
        runCatching {
            markovFile.parentFile?.mkdirs()
            markovFile.writeText(json.encodeToString(markovStats.toMap()), Charsets.UTF_8)
        }
    }

    suspend fun refreshActiveApiVersions(force: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastVersionScanMs) < 900_000L && activeApiVersions.isNotEmpty()) {
            return@withContext activeApiVersions
        }

        val discoveredVersions = linkedSetOf<String>()
        fun parseDiscoveryDoc(body: String): Pair<String?, String?> = runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            val v = root["version"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            val dp = root["resources"]?.jsonObject?.get("decisions")?.jsonObject
                ?.get("methods")?.jsonObject?.get("create")?.jsonObject
                ?.let { m -> m["flatPath"]?.jsonPrimitive?.content ?: m["path"]?.jsonPrimitive?.content }
            v to dp
        }.getOrDefault(null to null)

        runCatching {
            probeClient.newCall(Request.Builder().url("https://generativelanguage.googleapis.com/\$discovery/rest").build())
                .execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull()?.let { rootBody ->
            parseDiscoveryDoc(rootBody).first?.let { discoveredVersions += it }
        }

        runCatching {
            probeClient.newCall(Request.Builder().url("https://www.googleapis.com/discovery/v1/apis").build())
                .execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull()?.let { dirBody ->
            runCatching {
                json.parseToJsonElement(dirBody).jsonObject["items"]?.jsonArray.orEmpty().forEach { el ->
                    val o = el.jsonObject
                    if (o["name"]?.jsonPrimitive?.content == "generativelanguage") {
                        o["version"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { discoveredVersions += it }
                    }
                }
            }
        }

        val seedVers = (discoveredVersions + listOf("v1alpha", "v1beta", "v1")).toList()
        val foundMap = linkedMapOf<String, String?>()

        suspend fun probeVersion(ver: String): Boolean {
            val url = "https://generativelanguage.googleapis.com/\$discovery/rest?version=$ver"
            val body = runCatching {
                probeClient.newCall(Request.Builder().url(url).build()).execute().use {
                    if (it.isSuccessful) it.body?.string() else null
                }
            }.getOrNull() ?: return false
            val (_, dp) = parseDiscoveryDoc(body)
            foundMap[ver] = dp?.trimStart('/')
            return true
        }

        coroutineScope { seedVers.map { ver -> async { ver to probeVersion(ver) } }.awaitAll() }

        var major = 2
        while (major <= 40) {
            val candidates = listOf("v$major", "v${major}beta", "v${major}alpha")
            val hits = coroutineScope { candidates.map { c -> async { probeVersion(c) } }.awaitAll() }
            if (hits.none { it }) break
            major++
        }

        if (foundMap.isNotEmpty()) {
            activeApiVersions = foundMap.keys.toList()
            decisionEndpointPathByVer = foundMap.mapNotNull { (v, p) -> p?.let { v to it } }.toMap()
            lastVersionScanMs = now
        }
        activeApiVersions
    }

    fun decisionUrlFor(ver: String): String {
        val path = decisionEndpointPathByVer[ver] ?: "$ver/decisions"
        return "https://generativelanguage.googleapis.com/$path"
    }

    private fun classifyNature(id: String, desc: String, methods: List<String>): ModelNature {
        val low = "$id $desc".lowercase()
        return when {
            "createDecision" in methods -> ModelNature.DECISION
            "embedContent" in methods && "generateContent" !in methods -> ModelNature.EMBEDDING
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

    suspend fun discoverAllKeysParallel(apiKeys: List<String>, forceRefresh: Boolean = false): List<List<DiscoveredModel>> =
        withContext(Dispatchers.IO) {
            if (apiKeys.isEmpty()) return@withContext emptyList()
            refreshActiveApiVersions(force = forceRefresh)
            coroutineScope {
                apiKeys.map { k -> async { discoverAllModels(k, forceRefresh = forceRefresh) } }.awaitAll()
            }
        }

    suspend fun discoverAllModels(
        apiKey: String,
        forceRefresh: Boolean = false
    ): List<DiscoveredModel> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        val cached = cacheByKey[apiKey]
        if (!forceRefresh && cached != null && (now - cached.first) < 900_000L && cached.second.isNotEmpty()) {
            return@withContext cached.second
        }

        val versionsToScan = refreshActiveApiVersions(force = forceRefresh)
        val versionBodies = coroutineScope {
            versionsToScan.map { ver ->
                async {
                    val req = Request.Builder()
                        .url("https://generativelanguage.googleapis.com/$ver/models?pageSize=200")
                        .addHeader("x-goog-api-key", apiKey.trim())
                        .build()
                    ver to runCatching {
                        http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
                    }.getOrNull()
                }
            }.awaitAll()
        }

        val byId = linkedMapOf<String, DiscoveredModel>()
        val foundLive = linkedSetOf<String>()

        for ((ver, body) in versionBodies) {
            if (body.isNullOrBlank()) continue
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: continue
            for (el in root["models"]?.jsonArray.orEmpty()) {
                val obj = el.jsonObject
                val methods = obj["supportedGenerationMethods"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                val id = obj["name"]?.jsonPrimitive?.content?.removePrefix("models/")?.trim().orEmpty()
                if (id.isBlank()) continue
                if ("bidiGenerateContent" in methods) foundLive += id

                val disp = obj["displayName"]?.jsonPrimitive?.content.orEmpty()
                val desc = obj["description"]?.jsonPrimitive?.content.orEmpty()
                val inTok = obj["inputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0
                val outTok = obj["outputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0
                val thinking = obj["thinking"]?.jsonPrimitive?.booleanOrNull == true
                val nature = classifyNature(id, desc, methods)

                if (nature == ModelNature.TEXT_CHAT && (inTok < 8_000 || outTok < 2_048)) continue

                val existing = byId[id]
                val betterVer = existing == null || (existing.apiVersion == "v1alpha" && ver != "v1alpha")
                if (betterVer) {
                    val low = id.lowercase()
                    val isDecision = nature == ModelNature.DECISION
                    val isLite = "lite" in low
                    val isGemma = "gemma" in low
                    val effectiveVer = if (isDecision && ver == "v1alpha") {
                        versionsToScan.firstOrNull { it != "v1alpha" && it in decisionEndpointPathByVer } ?: "v1beta"
                    } else ver
                    byId[id] = DiscoveredModel(
                        id = id,
                        displayName = disp.ifBlank { id },
                        provider = ProviderKind.GEMINI,
                        apiVersion = effectiveVer,
                        inputLimit = inTok,
                        outputLimit = outTok.coerceAtMost(65_536),
                        rpmLimit = when {
                            isDecision -> 200
                            isGemma -> 30
                            isLite -> 15
                            else -> 5
                        },
                        tpmLimit = when {
                            isDecision -> 50_000
                            isGemma -> 16_000
                            else -> 250_000
                        },
                        rpdLimit = when {
                            isDecision -> 10_000
                            isGemma -> 14_400
                            isLite -> 500
                            else -> 20
                        },
                        minGapMs = when {
                            isDecision -> 350L
                            isGemma || isLite -> 3_800L
                            else -> 11_000L
                        },
                        dynamicScore = 0.0,
                        nature = nature,
                        supportsThinking = thinking,
                        supportedMethods = methods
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
        forceRefresh: Boolean = false,
        keyHash: String? = null,
        preferHighRpd: Boolean = false
    ): List<DiscoveredModel> {
        val all = discoverAllModels(apiKey, forceRefresh)
        return sortTextModels(all.filter { it.nature == ModelNature.TEXT_CHAT }, preferQuality, keyHash, preferHighRpd)
    }

    suspend fun discoverByNature(
        apiKey: String,
        nature: ModelNature,
        forceRefresh: Boolean = false,
        keyHash: String? = null
    ): List<DiscoveredModel> {
        val all = discoverAllModels(apiKey, forceRefresh).filter { it.nature == nature }
        return if (nature == ModelNature.TEXT_CHAT) sortTextModels(all, preferQuality = false, keyHash = keyHash)
        else all.sortedByDescending {
            val markov = keyHash?.let { kh -> getMarkovStats(kh, it.id)?.markovScore() } ?: 0.0
            markov + (versionRegex.find(it.id.lowercase())?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0) -
                (if ("preview" in it.id.lowercase()) 0.3 else 0.0)
        }
    }

    suspend fun probeAllKeysMatrix(
        apiKeys: List<String>,
        keyHasher: (String) -> String,
        ptDay: String,
        quotaDao: AiQuotaDao
    ): String = withContext(Dispatchers.IO) {
        if (apiKeys.isEmpty()) return@withContext "Aucune clé API."

        quotaDao.getAllStates().filter { it.dailyBlocked }.forEach { st ->
            quotaDao.upsert(st.copy(dailyBlocked = false))
        }

        val perKeyAll = discoverAllKeysParallel(apiKeys, forceRefresh = true)
        val perKeyDiscovered = apiKeys.mapIndexed { idx, k ->
            Triple(idx + 1, k, perKeyAll.getOrElse(idx) { emptyList() }.filter {
                it.nature in setOf(ModelNature.DECISION, ModelNature.TEXT_CHAT, ModelNature.IMAGE_GEN, ModelNature.TTS_AUDIO, ModelNature.SPECIALIZED)
            })
        }

        val payloadText = """{"contents":[{"role":"user","parts":[{"text":"ok"}]}],"generationConfig":{"maxOutputTokens":4}}"""
        val payloadImg = """{"contents":[{"role":"user","parts":[{"text":"tiny dot"}]}],"generationConfig":{"responseModalities":["IMAGE","TEXT"]}}"""
        val payloadTts = """{"contents":[{"role":"user","parts":[{"text":"Read aloud: Bonjour."}]}],"generationConfig":{"responseModalities":["AUDIO"]}}"""

        val matrix = linkedMapOf<Triple<String, ModelNature, Int>, MutableMap<Int, String>>()

        coroutineScope {
            val jobs = perKeyDiscovered.flatMap { (keyNum, apiKey, models) ->
                val kh = keyHasher(apiKey)
                models.map { spec ->
                    async {
                        val (url, pl) = when (spec.nature) {
                            ModelNature.DECISION -> decisionUrlFor(spec.apiVersion) to
                                """{"model":"${spec.id}","input":"ok","questions":{"c":{"type":"choice","instructions":"Pick","criteria":{"A":"Simple","B":"Complex"}}}}"""
                            ModelNature.IMAGE_GEN -> "https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent" to payloadImg
                            ModelNature.TTS_AUDIO -> "https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent" to payloadTts
                            else -> "https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent" to payloadText
                        }
                        val rq = Request.Builder()
                            .url(url)
                            .addHeader("x-goog-api-key", apiKey)
                            .post(pl.toRequestBody("application/json".toMediaType()))
                            .build()
                        val t0 = System.currentTimeMillis()
                        val outcome = runCatching {
                            probeClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() }
                        }
                        val latMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                        val symbol = if (outcome.isFailure) {
                            recordOutcome(kh, spec.id, success = false, latencyMs = latMs, httpCode = 408)
                            "⏱"
                        } else {
                            val (code, _) = outcome.getOrThrow()
                            val stateKey = "$kh|${spec.id}"
                            val cur = quotaDao.getState(stateKey) ?: AiModelStateEntity(stateKey, ptDay)
                            when (code) {
                                200 -> {
                                    recordOutcome(kh, spec.id, success = true, latencyMs = latMs, httpCode = 200)
                                    quotaDao.upsert(cur.copy(pacificDay = ptDay, dailyBlocked = false, cooldownUntilMs = 0L))
                                    "✅${latMs}ms"
                                }
                                503 -> {
                                    recordOutcome(kh, spec.id, success = false, latencyMs = latMs, httpCode = 503)
                                    "⏳503"
                                }
                                else -> {
                                    recordOutcome(kh, spec.id, success = false, latencyMs = latMs, httpCode = code)
                                    "❌$code"
                                }
                            }
                        }
                        Triple(spec, keyNum, symbol)
                    }
                }
            }.awaitAll()

            for ((spec, keyNum, symbol) in jobs) {
                val key = Triple(spec.id, spec.nature, spec.inputLimit)
                matrix.getOrPut(key) { sortedMapOf() }[keyNum] = symbol
            }
        }

        val sb = StringBuilder("Versions API actives : ${activeApiVersions.joinToString(", ")}\n\n")
        for (nat in listOf(ModelNature.DECISION, ModelNature.TEXT_CHAT, ModelNature.IMAGE_GEN, ModelNature.TTS_AUDIO, ModelNature.SPECIALIZED)) {
            val rows = matrix.entries.filter { it.key.second == nat }
                .sortedByDescending { e -> e.value.values.count { it.startsWith("✅") } * 100 - e.value.values.count { it.startsWith("❌") } }
            if (rows.isEmpty()) continue
            sb.append("### ${nat.name} (${rows.size} modèles × ${apiKeys.size} clés)\n")
            rows.forEach { (meta, cols) ->
                val okKeys = cols.filterValues { it.startsWith("✅") }.keys
                val statusStr = cols.entries.joinToString(" ") { "#${it.key}:${it.value}" }
                val star = if (okKeys.isNotEmpty()) "★ " else ""
                sb.append("$star${meta.first} (in:${meta.third / 1000}k) → $statusStr\n")
            }
            sb.append("\n")
        }
        val fullFirst = perKeyAll.firstOrNull().orEmpty()
        for (nat in listOf(ModelNature.LIVE_BIDI, ModelNature.MUSIC_AUDIO, ModelNature.VIDEO_GEN, ModelNature.EMBEDDING)) {
            val list = fullFirst.filter { it.nature == nat }
            if (list.isNotEmpty()) {
                sb.append("### ${nat.name} (${list.size} découverts)\n")
                list.forEach { sp ->
                    sb.append("• ${sp.id} (${sp.apiVersion} | in:${sp.inputLimit / 1000}k | ${sp.supportedMethods.joinToString(",")})\n")
                }
                sb.append("\n")
            }
        }
        lastMarkovRefreshMs = System.currentTimeMillis()
        sb.toString().trim()
    }

    suspend fun discoverOpenAiCompatModels(baseUrl: String, apiKey: String?): List<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext emptyList()
        val cleanBase = normalizeOpenAiBaseUrl(baseUrl)
        val reqB = Request.Builder().url("$cleanBase/models")
        if (!apiKey.isNullOrBlank()) reqB.addHeader("Authorization", "Bearer ${apiKey.trim()}")
        val raw = runCatching { probeClient.newCall(reqB.build()).execute().use { if (it.isSuccessful) it.body?.string() else null } }.getOrNull() ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return@withContext emptyList()
        root["data"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }.sorted()
    }

    suspend fun discoverOpenAiCompatDiscovered(
        providerTag: String,
        baseUrl: String,
        apiKey: String?,
        filterFreeOnly: Boolean = false,
        forceRefresh: Boolean = false
    ): List<DiscoveredModel> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || apiKey.isNullOrBlank()) return@withContext emptyList()
        val cleanBase = normalizeOpenAiBaseUrl(baseUrl)
        val cacheKey = "$providerTag|$cleanBase|$filterFreeOnly"
        val now = System.currentTimeMillis()
        val cached = openAiCache[cacheKey]
        if (!forceRefresh && cached != null && (now - cached.first) < 900_000L && cached.second.isNotEmpty()) {
            return@withContext sortOpenAiModels(providerTag, cached.second, now)
        }

        val req = Request.Builder()
            .url("$cleanBase/models")
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .build()
        val raw = runCatching {
            probeClient.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull() ?: return@withContext emptyList()

        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return@withContext emptyList()
        val items = root["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (id.isBlank()) return@mapNotNull null
            val low = id.lowercase()
            if (filterFreeOnly && !low.endsWith(":free")) return@mapNotNull null
            if (Regex("(whisper|tts|guard|embed|moderation|audio|image|vision-preview)", RegexOption.IGNORE_CASE).containsMatchIn(low)) {
                return@mapNotNull null
            }
            val ctxLen = obj["context_window"]?.jsonPrimitive?.intOrNull
                ?: obj["context_length"]?.jsonPrimitive?.intOrNull
                ?: 32_768
            val outLen = obj["max_completion_tokens"]?.jsonPrimitive?.intOrNull
                ?: obj["top_provider"]?.jsonObject?.get("max_completion_tokens")?.jsonPrimitive?.intOrNull
                ?: 4_096
            DiscoveredModel(
                id = id,
                displayName = obj["name"]?.jsonPrimitive?.content.orEmpty().ifBlank { id },
                provider = ProviderKind.OPENAI_COMPAT,
                apiVersion = providerTag,
                inputLimit = ctxLen,
                outputLimit = outLen.coerceIn(1024, 16_384),
                rpmLimit = 30,
                tpmLimit = 100_000,
                rpdLimit = 1_000,
                minGapMs = 500L,
                dynamicScore = 0.0,
                nature = ModelNature.TEXT_CHAT
            )
        }
        if (items.isNotEmpty()) openAiCache[cacheKey] = now to items
        sortOpenAiModels(providerTag, items, now)
    }

    private fun sortOpenAiModels(providerTag: String, models: List<DiscoveredModel>, nowMs: Long): List<DiscoveredModel> {
        return models.map { m ->
            val mk = getMarkovStats(providerTag, m.id)?.markovScore(nowMs) ?: 600.0
            val sizeBonus = when {
                "70b" in m.id.lowercase() || "72b" in m.id.lowercase() -> 40.0
                "32b" in m.id.lowercase() || "27b" in m.id.lowercase() -> 30.0
                "8b" in m.id.lowercase() || "9b" in m.id.lowercase() -> 20.0
                else -> 10.0
            }
            m.copy(dynamicScore = mk + sizeBonus)
        }.sortedByDescending { it.dynamicScore }
    }

    fun normalizeOpenAiBaseUrl(raw: String): String {
        val clean = raw.trim().trimEnd('/')
        return when {
            clean == "https://groq.com" -> "https://api.groq.com/openai/v1"
            clean == "https://openrouter.ai" -> "https://openrouter.ai/api/v1"
            else -> clean
        }
    }

    fun discoverLocalModels(searchRoot: File): List<File> {
        if (!searchRoot.exists()) return emptyList()
        return searchRoot.walkTopDown().maxDepth(4)
            .filter { it.isFile && (it.extension.equals("litertlm", true) || it.extension.equals("task", true)) }
            .sortedByDescending { it.length() }.toList()
    }

    private fun sortTextModels(
        models: List<DiscoveredModel>,
        preferQuality: Boolean,
        keyHash: String? = null,
        preferHighRpd: Boolean = false
    ): List<DiscoveredModel> {
        val now = System.currentTimeMillis()
        return models.map { m ->
            val low = m.id.lowercase()
            val isLite = "lite" in low
            val isGemma = "gemma" in low
            val isStandard = isStandardTierName(low)
            val isLatestAlias = low.endsWith("-latest")
            val verNum = versionRegex.find(low)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val markov = keyHash?.let { getMarkovStats(it, m.id)?.markovScore(now) }
                ?: if (isModelVerifiedHealthy(m.id)) 350.0 else 0.0
            val tier = when {
                preferHighRpd && m.rpdLimit >= 1000 -> 150.0
                isGemma -> 20.0
                !isStandard -> 40.0
                preferQuality -> if (!isLite) 120.0 else 95.0
                else -> if (isLite) 120.0 else 90.0
            }
            val latestBonus = if (isLatestAlias) 1.5 else 0.0
            val previewPen = if ("preview" in low || "exp" in low) -0.4 else 0.0
            val v1b = if (m.apiVersion == "v1beta") 0.1 else 0.0
            m.copy(dynamicScore = markov + tier + verNum + latestBonus + previewPen + v1b)
        }.sortedByDescending { it.dynamicScore }
    }
}
