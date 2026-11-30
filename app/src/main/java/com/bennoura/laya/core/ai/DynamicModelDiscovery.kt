package com.bennoura.laya.core.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

enum class ProviderKind { GEMINI, OPENAI_COMPAT, LOCAL_LITERT }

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
    val dynamicScore: Double
)

class DynamicModelDiscovery(private val http: OkHttpClient) {
    private val json = Json { ignoreUnknownKeys = true }
    private val excludedRegex = Regex(
        "(tts|audio|image|imagen|veo|lyria|embedding|aqa|robotics|computer-use|live|customtools|antigravity|deep-research|transcribe|nano-banana|omni|carbon|argon|neon|genie|-pro|^gemini-2\\.0-flash|^gemini-2-flash)",
        RegexOption.IGNORE_CASE
    )
    private val versionRegex = Regex("""(\d+(?:\.\d+)?)""")

    @Volatile private var cacheByKey = mutableMapOf<String, Pair<Long, List<DiscoveredModel>>>()
    @Volatile var liveAudioModels: List<String> = emptyList()
        private set

    suspend fun discoverGeminiModels(
        apiKey: String,
        preferQuality: Boolean,
        forceRefresh: Boolean = false
    ): List<DiscoveredModel> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        val cached = cacheByKey[apiKey]
        if (!forceRefresh && cached != null && (now - cached.first) < 1_800_000L && cached.second.isNotEmpty()) {
            return@withContext sortModels(cached.second, preferQuality)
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
                if ("bidiGenerateContent" in methods && id.isNotBlank()) foundLive += id
                if ("generateContent" !in methods) continue

                val disp = obj["displayName"]?.jsonPrimitive?.content.orEmpty()
                val desc = obj["description"]?.jsonPrimitive?.content.orEmpty()
                val inTok = obj["inputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0
                val outTok = obj["outputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0

                if (id.isBlank() || id.endsWith("-latest", ignoreCase = true)) continue
                if (excludedRegex.containsMatchIn(id) || excludedRegex.containsMatchIn(desc)) continue
                if (inTok < 8_000 || outTok < 2_048) continue

                if (id !in byId) {
                    val low = id.lowercase()
                    val isLite = "lite" in low
                    val isGemma = "gemma" in low
                    byId[id] = DiscoveredModel(
                        id = id, displayName = disp.ifBlank { id }, provider = ProviderKind.GEMINI, apiVersion = ver,
                        inputLimit = inTok, outputLimit = outTok.coerceAtMost(65_536),
                        rpmLimit = if (isGemma) 25 else if (isLite) 14 else 4,
                        tpmLimit = if (isGemma) 14_000 else 220_000,
                        rpdLimit = if (isGemma) 14_000 else if (isLite) 480 else 20,
                        minGapMs = if (isGemma || isLite) 4_500L else 13_000L, dynamicScore = 0.0
                    )
                }
            }
        }

        if (foundLive.isNotEmpty()) liveAudioModels = foundLive.toList()
        val discovered = byId.values.toList()
        if (discovered.isNotEmpty()) cacheByKey[apiKey] = now to discovered
        sortModels(discovered, preferQuality)
    }

    suspend fun discoverOpenAiCompatModels(baseUrl: String, apiKey: String?): List<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext emptyList()
        val reqB = Request.Builder().url("${baseUrl.trimEnd('/')}/models")
        if (!apiKey.isNullOrBlank()) reqB.addHeader("Authorization", "Bearer ${apiKey.trim()}")
        val raw = runCatching { http.newCall(reqB.build()).execute().use { if (it.isSuccessful) it.body?.string() else null } }.getOrNull() ?: return@withContext emptyList()
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return@withContext emptyList()
        root["data"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }.filter { !excludedRegex.containsMatchIn(it) }.sorted()
    }

    fun discoverLocalModels(searchRoot: File): List<File> {
        if (!searchRoot.exists()) return emptyList()
        return searchRoot.walkTopDown().maxDepth(4)
            .filter { it.isFile && (it.extension.equals("litertlm", true) || it.extension.equals("task", true)) }
            .sortedByDescending { it.length() }.toList()
    }

    private fun sortModels(models: List<DiscoveredModel>, preferQuality: Boolean): List<DiscoveredModel> {
        return models.map { m ->
            val low = m.id.lowercase(); val isLite = "lite" in low; val isGemma = "gemma" in low
            val verNum = versionRegex.find(low)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val tier = when { isGemma -> 30.0; preferQuality -> if (!isLite) 100.0 else 80.0; else -> if (isLite) 100.0 else 80.0 }
            val previewPen = if ("preview" in low || "exp" in low) -0.2 else 0.0
            val v1b = if (m.apiVersion == "v1beta") 0.1 else 0.0
            m.copy(dynamicScore = tier + verNum + previewPen + v1b)
        }.sortedByDescending { it.dynamicScore }
    }
}
