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

class DynamicModelDiscovery(private val http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }
    private val versionRegex = Regex("""(\d+(?:\.\d+)?)""")
    private val probeClient = http.newBuilder().readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()

    @Volatile private var cacheByKey = mutableMapOf<String, Pair<Long, List<DiscoveredModel>>>()
    @Volatile var liveAudioModels: List<String> = emptyList()
        private set
    @Volatile var activeApiVersions: List<String> = listOf("v1alpha", "v1beta", "v1")
        private set
    @Volatile var decisionEndpointPathByVer: Map<String, String> = emptyMap()
        private set
    @Volatile private var lastVersionScanMs: Long = 0L

    // Chaine de Markov persistante PAR COUPLE (keyHash|modelId) : true = 200 OK, false = dernier echec
    private val pairHealth = ConcurrentHashMap<String, Boolean>()
    private val markovFile = File("/storage/emulated/0/Download/LayaOmni/markov_health.json")
    @Volatile private var lastMarkovRefreshMs: Long = 0L

    init {
        runCatching {
            if (markovFile.exists()) {
                lastMarkovRefreshMs = markovFile.lastModified()
                val obj = json.parseToJsonElement(markovFile.readText()).jsonObject
                obj.forEach { (k, v) -> v.jsonPrimitive.booleanOrNull?.let { pairHealth[k] = it } }
            }
        }
    }

    fun isMarkovStale(maxAgeMs: Long = 7_200_000L): Boolean =
        pairHealth.isEmpty() || (System.currentTimeMillis() - lastMarkovRefreshMs) > maxAgeMs

    fun invalidateAllCaches() {
        cacheByKey.clear()
        lastVersionScanMs = 0L
        lastMarkovRefreshMs = 0L
    }

    fun setPairHealth(keyHash: String, modelId: String, healthy: Boolean) {
        val k = "$keyHash|$modelId"
        if (pairHealth[k] == healthy) return
        pairHealth[k] = healthy
        runCatching {
            markovFile.parentFile?.mkdirs()
            val entries = pairHealth.entries.joinToString(",") { "\"${it.key}\":${it.value}" }
            markovFile.writeText("{$entries}")
        }
    }

    fun getPairHealth(keyHash: String, modelId: String): Boolean? = pairHealth["$keyHash|$modelId"]

    fun isModelVerifiedHealthy(modelId: String): Boolean =
        pairHealth.entries.any { it.key.endsWith("|$modelId") && it.value }

    fun clearHealthCache() = pairHealth.clear()

    /**
     * Decouvre dynamiquement les versions d'API et chemins REST depuis :
     * 1) Le depot racine /$discovery/rest (sans version figee)
     * 2) L'annuaire global googleapis.com/discovery/v1/apis
     * 3) Une recherche progressive/degressive dynamique (v1..vN jusqu'au premier 404)
     */
    suspend fun refreshActiveApiVersions(force: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastVersionScanMs) < 3_600_000L && activeApiVersions.isNotEmpty()) {
            return@withContext activeApiVersions
        }

        val discoveredVersions = linkedSetOf<String>()
        val decPaths = mutableMapOf<String, String>()

        fun parseDiscoveryDoc(body: String): Pair<String?, String?> {
            return runCatching {
                val root = json.parseToJsonElement(body).jsonObject
                val v = root["version"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                val dp = root["resources"]?.jsonObject?.get("decisions")?.jsonObject
                    ?.get("methods")?.jsonObject?.get("create")?.jsonObject
                    ?.let { m -> m["flatPath"]?.jsonPrimitive?.content ?: m["path"]?.jsonPrimitive?.content }
                v to dp
            }.getOrDefault(null to null)
        }

        // 1. Racine $discovery/rest sans parametre version
        runCatching {
            probeClient.newCall(Request.Builder().url("https://generativelanguage.googleapis.com/\$discovery/rest").build())
                .execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull()?.let { rootBody ->
            val (v, dp) = parseDiscoveryDoc(rootBody)
            if (v != null) {
                discoveredVersions += v
                if (dp != null) decPaths[v] = dp.trimStart('/')
            }
        }

        // 2. Annuaire global Discovery (filtre client-side sur generativelanguage)
        runCatching {
            probeClient.newCall(Request.Builder().url("https://www.googleapis.com/discovery/v1/apis").build())
                .execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull()?.let { dirBody ->
            runCatching {
                val items = json.parseToJsonElement(dirBody).jsonObject["items"]?.jsonArray.orEmpty()
                items.forEach { el ->
                    val o = el.jsonObject
                    if (o["name"]?.jsonPrimitive?.content == "generativelanguage") {
                        o["version"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { discoveredVersions += it }
                    }
                }
            }
        }

        // 3. Probe dynamique v1* + escalade progressive v2, v3... tant que l'API repond 200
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

        coroutineScope {
            seedVers.map { ver -> async { ver to probeVersion(ver) } }.awaitAll()
        }

        // Escalade progressive v2, v3, ..., vN sans plafond code en dur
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

        val versionsToScan = refreshActiveApiVersions(force = forceRefresh)
        val byId = linkedMapOf<String, DiscoveredModel>()
        val foundLive = linkedSetOf<String>()

        for (ver in versionsToScan) {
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
                // Aucun filtrage : tous les modeles exposes sont conserves

                val disp = obj["displayName"]?.jsonPrimitive?.content.orEmpty()
                val desc = obj["description"]?.jsonPrimitive?.content.orEmpty()
                val inTok = obj["inputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0
                val outTok = obj["outputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0
                val thinking = obj["thinking"]?.jsonPrimitive?.booleanOrNull == true
                val nature = classifyNature(id, desc, methods)

                if (nature == ModelNature.TEXT_CHAT && (inTok < 8_000 || outTok < 2_048)) continue

                // Choisit la version d'API la plus stable pour l'appel (v1beta/v1 prioritaire sur v1alpha)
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
                            isGemma -> 25
                            isLite -> 14
                            else -> 4
                        },
                        tpmLimit = when {
                            isDecision -> 50_000
                            isGemma -> 14_000
                            else -> 220_000
                        },
                        rpdLimit = when {
                            isDecision -> 10_000
                            isGemma -> 14_000
                            isLite -> 480
                            else -> 20
                        },
                        minGapMs = when {
                            isDecision -> 350L
                            isGemma || isLite -> 4_000L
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
            val hBonus = when (keyHash?.let { kh -> getPairHealth(kh, it.id) }) {
                true -> 500.0
                false -> -200.0
                null -> 0.0
            }
            hBonus + (versionRegex.find(it.id.lowercase())?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0) -
                (if ("preview" in it.id.lowercase()) 0.3 else 0.0)
        }
    }

    /**
     * Sonde Multi-Cles en Matrice Complete : teste TOUTES les cles sur TOUTES les natures
     * (DECISION, TEXT_CHAT, IMAGE_GEN, TTS_AUDIO) sans quarantaine.
     */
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

        refreshActiveApiVersions(force = true)

        val perKeyDiscovered = apiKeys.mapIndexed { idx, k ->
            Triple(idx + 1, k, discoverAllModels(k, forceRefresh = true).filter {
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
                        val outcome = runCatching {
                            probeClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() }
                        }
                        val symbol = if (outcome.isFailure) {
                            setPairHealth(kh, spec.id, false)
                            "⏱"
                        } else {
                            val (code, _) = outcome.getOrThrow()
                            val stateKey = "$kh|${spec.id}"
                            val cur = quotaDao.getState(stateKey) ?: AiModelStateEntity(stateKey, ptDay)
                            when (code) {
                                200 -> {
                                    setPairHealth(kh, spec.id, true)
                                    quotaDao.upsert(cur.copy(pacificDay = ptDay, dailyBlocked = false, cooldownUntilMs = 0L))
                                    "✅"
                                }
                                503 -> {
                                    setPairHealth(kh, spec.id, false)
                                    "⏳"
                                }
                                else -> {
                                    setPairHealth(kh, spec.id, false)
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
                .sortedByDescending { e -> e.value.values.count { it == "✅" } * 100 - e.value.values.count { it.startsWith("❌") } }
            if (rows.isEmpty()) continue
            sb.append("### ${nat.name} (${rows.size} modèles × ${apiKeys.size} clés)\n")
            rows.forEach { (meta, cols) ->
                val okKeys = cols.filterValues { it == "✅" }.keys
                val statusStr = cols.entries.joinToString(" ") { "#${it.key}:${it.value}" }
                val star = if (okKeys.isNotEmpty()) "★ " else ""
                sb.append("$star${meta.first} (${meta.third / 1000}k) → $statusStr\n")
            }
            sb.append("\n")
        }
        val fullFirst = discoverAllModels(apiKeys.first(), forceRefresh = false)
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

    private fun sortTextModels(
        models: List<DiscoveredModel>,
        preferQuality: Boolean,
        keyHash: String? = null,
        preferHighRpd: Boolean = false
    ): List<DiscoveredModel> {
        return models.map { m ->
            val low = m.id.lowercase()
            val isLite = "lite" in low
            val isGemma = "gemma" in low
            val isStandard = isStandardTierName(low)
            val isLatestAlias = low.endsWith("-latest")
            val verNum = versionRegex.find(low)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val healthBonus = when (keyHash?.let { getPairHealth(it, m.id) }) {
                true -> 1500.0
                false -> -900.0
                null -> if (isModelVerifiedHealthy(m.id)) 300.0 else -120.0
            }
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
            m.copy(dynamicScore = healthBonus + tier + verNum + latestBonus + previewPen + v1b)
        }.sortedByDescending { it.dynamicScore }
    }
}
