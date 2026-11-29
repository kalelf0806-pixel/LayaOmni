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
    private val nonTextRegex = Regex(
        "(tts|audio|image|imagen|veo|lyria|embedding|aqa|robotics|computer-use|live|customtools|antigravity|deep-research|transcribe|nano-banana|omni|carbon|argon|neon)",
        RegexOption.IGNORE_CASE
    )
    private val versionRegex = Regex("""(\d+(?:\.\d+)?)""")

    @Volatile private var cache: List<DiscoveredModel> = emptyList()
    @Volatile private var cacheTs: Long = 0L

    suspend fun discoverGeminiModels(
        apiKey: String,
        preferQuality: Boolean,
        forceRefresh: Boolean = false
    ): List<DiscoveredModel> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext emptyList()
        val now = System.currentTimeMillis()
        if (!forceRefresh && cache.isNotEmpty() && (now - cacheTs) < 1_800_000L) {
            return@withContext sortModels(cache, preferQuality)
        }

        val byId = linkedMapOf<String, DiscoveredModel>()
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
                val methods = obj["supportedGenerationMethods"]?.jsonArray
                    ?.map { it.jsonPrimitive.content }.orEmpty()
                if ("generateContent" !in methods) continue

                val id = obj["name"]?.jsonPrimitive?.content?.removePrefix("models/")?.trim().orEmpty()
                val disp = obj["displayName"]?.jsonPrimitive?.content.orEmpty()
                val desc = obj["description"]?.jsonPrimitive?.content.orEmpty()
                val inTok = obj["inputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0
                val outTok = obj["outputTokenLimit"]?.jsonPrimitive?.intOrNull ?: 0

                if (id.isBlank() || id.endsWith("-latest", ignoreCase = true)) continue
                if (nonTextRegex.containsMatchIn(id) || nonTextRegex.containsMatchIn(desc)) continue
                if (inTok < 32_000 || outTok < 4_096) continue

                if (id !in byId) {
                    val low = id.lowercase()
                    val isLite = "lite" in low
                    val isPro = "-pro" in low || low.endsWith("pro")
                    byId[id] = DiscoveredModel(
                        id = id,
                        displayName = disp.ifBlank { id },
                        provider = ProviderKind.GEMINI,
                        apiVersion = ver,
                        inputLimit = inTok,
                        outputLimit = outTok.coerceAtMost(65_536),
                        rpmLimit = if (isLite) 10 else if (isPro) 2 else 4,
                        tpmLimit = 160_000,
                        rpdLimit = if (isLite) 400 else 20,
                        minGapMs = if (isLite) 6_500L else 15_500L,
                        dynamicScore = 0.0
                    )
                }
            }
        }

        val discovered = byId.values.toList()
        if (discovered.isNotEmpty()) {
            cache = discovered
            cacheTs = now
        }
        sortModels(discovered, preferQuality)
    }

    suspend fun discoverOpenAiCompatModels(baseUrl: String, apiKey: String?): List<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext emptyList()
        val reqB = Request.Builder().url("${baseUrl.trimEnd('/')}/models")
        if (!apiKey.isNullOrBlank()) reqB.addHeader("Authorization", "Bearer ${apiKey.trim()}")
        val raw = runCatching {
            http.newCall(reqB.build()).execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull() ?: return@withContext emptyList()

        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return@withContext emptyList()
        root["data"]?.jsonArray.orEmpty().mapNotNull {
            it.jsonObject["id"]?.jsonPrimitive?.content
        }.filter { !nonTextRegex.containsMatchIn(it) }.sorted()
    }

    fun discoverLocalModels(searchRoot: File): List<File> {
        if (!searchRoot.exists()) return emptyList()
        return searchRoot.walkTopDown().maxDepth(4)
            .filter { it.isFile && (it.extension.equals("litertlm", true) || it.extension.equals("task", true)) }
            .sortedByDescending { it.length() }
            .toList()
    }

    private fun sortModels(models: List<DiscoveredModel>, preferQuality: Boolean): List<DiscoveredModel> {
        return models.map { m ->
            val low = m.id.lowercase()
            val isLite = "lite" in low
            val isPro = "-pro" in low || low.endsWith("pro")
            val isGemma = "gemma" in low
            val verNum = versionRegex.find(low)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val tier = when {
                isGemma -> 30.0
                preferQuality -> if (!isLite && !isPro) 100.0 else if (isLite) 80.0 else 40.0
                else -> if (isLite) 100.0 else if (!isPro) 80.0 else 40.0
            }
            val previewPen = if ("preview" in low || "exp" in low) -0.2 else 0.0
            val v1b = if (m.apiVersion == "v1beta") 0.1 else 0.0
            m.copy(dynamicScore = tier + verNum + previewPen + v1b)
        }.sortedByDescending { it.dynamicScore }
    }
}
