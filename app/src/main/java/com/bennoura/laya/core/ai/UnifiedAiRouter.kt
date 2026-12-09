package com.bennoura.laya.core.ai

import android.util.Base64
import android.util.Xml
import com.bennoura.laya.core.db.AiModelStateEntity
import com.bennoura.laya.core.db.AiQuotaDao
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.LayaLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

enum class AiMode { FAST_ECONOMY, HIGH_QUALITY, OFFLINE_LOCAL }

data class ChatMessageTurn(val role: String, val text: String)
data class MultimodalMedia(val file: File, val mimeType: String, val displayName: String = file.name)

@Serializable data class QuotaCallEntry(val ts: Long, val tokens: Int)
data class RoutableToolSpec(val id: String, val name: String, val description: String)

data class RouterResponse(
    val text: String,
    val modelUsed: String,
    val generatedImagePath: String? = null,
    val generatedAudioPath: String? = null,
    val skillDispatchId: String? = null,
    val preSkillId: String? = null,
    val webContextUsed: String? = null
)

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
    private val versionRegex = Regex("""(\d+(?:\.\d+)?)""")
    @Volatile private var lastPollinationsCallMs = 0L
    @Volatile private var googleImageCooldownUntil = 0L
    private val imageRoundRobinCounter = java.util.concurrent.atomic.AtomicInteger(0)
    private val polliMutex = Mutex()
    private val hfSpaceMutex = Mutex()
    private val hordeMutex = Mutex()
    @Volatile private var cachedPollinationsModels: Pair<Long, List<String>> = 0L to listOf("flux", "turbo")
    @Volatile private var cachedCfAccountId: String = ""
    private val callClient = http.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(55, TimeUnit.SECONDS)
        .build()
    private val webClient = http.newBuilder()
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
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
        onProgress: ((String) -> Unit)? = null,
        routableTools: List<RoutableToolSpec> = emptyList(),
        enableOrchestrator: Boolean = false,
        routingHintQuery: String = prompt,
        hasAttachments: Boolean = media.isNotEmpty()
    ): Result<RouterResponse> = withContext(Dispatchers.IO) {
        val globalMode = vault.getExecutionMode()
        if (mode == AiMode.OFFLINE_LOCAL || globalMode == ExecutionMode.LOCAL_ONLY) {
            onProgress?.invoke("Pipeline Local Gemma 4...")
            return@withContext runLocal(systemInstruction, prompt, keepLocalConversation, media)
        }

        val apiKeys = vault.getGeminiApiKeys()
        if (apiKeys.isEmpty() && media.isEmpty()) { tryGroqTextFallback(systemInstruction, history, prompt, temperature, jsonOutput, onProgress)?.let { return@withContext it } }
        if (apiKeys.isEmpty()) {
            return@withContext if (allowLocalFallback) {
                runLocal(systemInstruction, prompt, keepLocalConversation, media)
            } else {
                Result.failure(IllegalStateException("Aucune clé API Gemini configurée dans Système."))
            }
        }

        val ptDay = pacificDay()
        quotaDao.purgeStaleDays(ptDay)

        // Decouverte 0-token en PARALLELE sur toutes les cles (cache 15min, quasi instantane)
        onProgress?.invoke("Vérification matrice serveurs & Markov...")
        discovery.discoverAllKeysParallel(apiKeys, forceRefresh = false)

        // 1. Routage dynamique par nature + complexite (0 token si evident, sinon petit modele Cloud + tableau dynamique)
        val hintQ = routingHintQuery.ifBlank { prompt }
        var routedNature = when {
            enableOrchestrator && !jsonOutput && !hasAttachments && isImageGenerationIntent(hintQ) -> ModelNature.IMAGE_GEN
            enableOrchestrator && !jsonOutput && !hasAttachments && isTtsAudioIntent(hintQ) -> ModelNature.TTS_AUDIO
            else -> ModelNature.TEXT_CHAT
        }
        var effectivePreferQuality = (mode == AiMode.HIGH_QUALITY)

        val chosenOrchestrator = vault.getOrchestratorModelId()
        var preferHighRpd = false
        var decisionAllowsWeb: Boolean? = null
        if (enableOrchestrator && chosenOrchestrator.isNotBlank() && routedNature == ModelNature.TEXT_CHAT && !jsonOutput && mode == AiMode.FAST_ECONOMY && hintQ.isNotBlank()) {
            onProgress?.invoke("Orchestrateur ($chosenOrchestrator)...")
            val dec = classifyWithChosenOrchestrator(apiKeys, chosenOrchestrator, hintQ, hasMedia = hasAttachments, routableTools = routableTools)
            if (dec.skillId == "__VIDEO_GEN__") {
                val stDir = File(vault.imagesDir().parentFile, "Studio").apply { mkdirs() }
                val vidRes = generateVideoViaAgnes(prompt, stDir, onProgress)
                return@withContext vidRes.map { f -> RouterResponse("Vidéo générée dans `Download/LayaOmni/Studio/${f.name}` *(via Agnès Video 2.5)*.", "Agnes Video 2.5") }
            }
            if (dec.skillId != null) {
                return@withContext Result.success(RouterResponse("", chosenOrchestrator, skillDispatchId = dec.skillId))
            }
            if (dec.preSkillId != null) {
                return@withContext Result.success(RouterResponse("", chosenOrchestrator, preSkillId = dec.preSkillId))
            }
            routedNature = dec.nature
            decisionAllowsWeb = dec.needsWeb
            when (dec.complexity) {
                "TRIVIAL" -> { preferHighRpd = true; decisionAllowsWeb = false }
                "COMPLEX" -> effectivePreferQuality = true
            }
        }

        if (enableOrchestrator && !jsonOutput && !hasAttachments && isVideoGenerationIntent(hintQ)) {
            val stDir = File(vault.imagesDir().parentFile, "Studio").apply { mkdirs() }
            val vidRes = generateVideoViaAgnes(prompt, stDir, onProgress)
            return@withContext vidRes.map { f -> RouterResponse("Vidéo générée dans `Download/LayaOmni/Studio/${f.name}` *(via Agnès Video 2.5)*.", "Agnes Video 2.5") }
        }
        if (routedNature == ModelNature.IMAGE_GEN) {
            val imgRes = generateImageViaCloud(apiKeys, ptDay, prompt, onProgress)
            if (imgRes != null) return@withContext imgRes
        }
        if (routedNature == ModelNature.TTS_AUDIO) {
            val ttsRes = generateAudioViaCloud(apiKeys, ptDay, prompt, onProgress)
            if (ttsRes != null) return@withContext ttsRes
        }

        // 2. Enrichissement Web uniquement si 🌐 Web actif ET besoin reel de Web (0 bruit sur bonjour/fichiers)
        val shouldRunWeb = useGoogleSearch && !jsonOutput && hintQ.isNotBlank() && when {
            decisionAllowsWeb != null -> decisionAllowsWeb
            hasAttachments -> false
            hintQ.trim().split(Regex("\\s+")).size <= 3 -> false
            else -> true
        }
        var webCtxUsed: String? = null
        val effectivePrompt = if (shouldRunWeb) {
            onProgress?.invoke("Recherche Web gratuite en direct...")
            val webCtx = fetchFreeWebContext(hintQ)
            if (webCtx.isNotBlank()) {
                webCtxUsed = webCtx
                "$prompt\n\n=== RÉSULTATS WEB EN DIRECT (${java.time.LocalDate.now()}) ===\n$webCtx\n(Appuie-toi sur ces données récentes vérifiées si pertinentes.)"
            } else prompt
        } else prompt

        // 4. Construction dynamique de la file (cle, modele) trie par sante reelle + quotas RPD/RPM/TPM
        //    ZERO quarantaine : chaque modele peut etre tente sur chaque cle (notamment les cles early-bird)
        val encodedMedia = media.mapIndexedNotNull { idx, m ->
            if (m.file.exists() && m.file.length() <= 14_000_000L) {
                Triple("Image #${idx + 1} (${m.displayName}) :", m.mimeType, Base64.encodeToString(m.file.readBytes(), Base64.NO_WRAP))
            } else null
        }

        val estInputTokens = (effectivePrompt.length + systemInstruction.length + history.sumOf { it.text.length }) / 3 + encodedMedia.size * 512
        val statesMap = quotaDao.getAllStates().associateBy { it.modelKey }
        val nowMs = System.currentTimeMillis()

        data class KeyModelCandidate(
            val keyIdx: Int,
            val apiKey: String,
            val keyHash: String,
            val spec: DiscoveredModel,
            val st: AiModelStateEntity,
            val hist: List<QuotaCallEntry>,
            val needWaitMs: Long,
            val rankScore: Double
        )

        val candidates = apiKeys.flatMapIndexed { kIdx, apiKey ->
            val kh = sha8(apiKey)
            discovery.discoverGeminiModels(apiKey, preferQuality = effectivePreferQuality, forceRefresh = false, keyHash = kh, preferHighRpd = preferHighRpd)
                .mapNotNull { spec ->
                    if ((encodedMedia.isNotEmpty() || estInputTokens > 8_000) && "gemma" in spec.id.lowercase()) return@mapNotNull null
                    // Si le texte depasse spec.inputLimit (et pas de media bloquant), on autorise le decoupage automatique Map-Reduce sur spec.inputLimit

                    val stateKey = "$kh|${spec.id}"
                    val st = statesMap[stateKey]?.takeIf { it.pacificDay == ptDay } ?: AiModelStateEntity(stateKey, ptDay)
                    if (st.dailyCount >= spec.rpdLimit) return@mapNotNull null

                    val hist = runCatching { json.decodeFromString<List<QuotaCallEntry>>(st.minuteCallsJson) }
                        .getOrDefault(emptyList()).filter { nowMs - it.ts < 60_500L }
                    if (hist.size >= spec.rpmLimit || hist.sumOf { it.tokens } + estInputTokens + 1024 > spec.tpmLimit) {
                        return@mapNotNull null
                    }

                    val lastTs = hist.lastOrNull()?.ts ?: 0L
                    val waitMs = (lastTs + spec.minGapMs - nowMs).coerceAtLeast(0L)
                    val cdWait = (st.cooldownUntilMs - nowMs).coerceAtLeast(0L)
                    val rpdRatioBonus = ((spec.rpdLimit - st.dailyCount).toDouble() / spec.rpdLimit.coerceAtLeast(1)) * 5.0
                    val readyBonus = if (waitMs == 0L && cdWait == 0L) 80.0 else -cdWait / 1000.0
                    KeyModelCandidate(kIdx, apiKey, kh, spec, st, hist, maxOf(waitMs, cdWait), spec.dynamicScore + rpdRatioBonus + readyBonus)
                }
        }.sortedByDescending { it.rankScore }

        val deadlineMs = System.currentTimeMillis() + (apiKeys.size.coerceAtLeast(1) * 35_000L).coerceIn(45_000L, 180_000L)
        var networkAttempts = 0
        var timeoutCount = 0
        val skip503ThisCall = mutableSetOf<String>()
        var lastErr = "Aucun couple (clé, modèle) disponible dans les quotas actuels."

        for (cand in candidates) {
            if (networkAttempts >= 64 || timeoutCount >= 8 || System.currentTimeMillis() > deadlineMs) break
            if (cand.spec.id in skip503ThisCall) continue
            if (cand.needWaitMs > 8_000L) continue
            if (cand.needWaitMs > 0L) delay(cand.needWaitMs)

            networkAttempts++
            val remRpd = (cand.spec.rpdLimit - cand.st.dailyCount).coerceAtLeast(0)
            val safeChunkChars = ((cand.spec.inputLimit * 0.72) * 2.5).toInt().coerceAtLeast(16_000)

            // Si le texte complet tient dans spec.inputLimit -> envoi 100% integral ; sinon decoupage automatique a spec.inputLimit
            if (effectivePrompt.length > safeChunkChars && encodedMedia.isEmpty() && !jsonOutput) {
                val chunks = splitTextByBudget(effectivePrompt, safeChunkChars)
                onProgress?.invoke("Découpage auto (${chunks.size} blocs × ${cand.spec.inputLimit / 1000}k) sur ${cand.spec.id}...")
                val partials = mutableListOf<String>()
                var chunkFailed = false
                for ((cIdx, chunk) in chunks.withIndex()) {
                    onProgress?.invoke("${cand.spec.id} [Clé #${cand.keyIdx + 1}] — Partie ${cIdx + 1}/${chunks.size}...")
                    val partPrompt = "Voici la partie ${cIdx + 1}/${chunks.size} d'un long document. Extrais tous les éléments pertinents pour répondre à la demande finale :\n\n$chunk"
                    val plPart = buildGeminiPayload(cand.spec, systemInstruction, emptyList(), partPrompt, emptyList(), temperature, false)
                    val rqPart = Request.Builder()
                        .url("https://generativelanguage.googleapis.com/${cand.spec.apiVersion}/models/${cand.spec.id}:generateContent")
                        .addHeader("x-goog-api-key", cand.apiKey)
                        .post(plPart.toRequestBody("application/json".toMediaType())).build()
                    val t0 = System.currentTimeMillis()
                    val resPart = runCatching { callClient.newCall(rqPart).execute().use { it.code to it.body?.string().orEmpty() } }
                    val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    if (resPart.isFailure || resPart.getOrThrow().first != 200) {
                        val cCode = resPart.getOrNull()?.first ?: 408
                        discovery.recordOutcome(cand.keyHash, cand.spec.id, false, lat, cCode)
                        chunkFailed = true; break
                    }
                    val txt = extractGeminiText(resPart.getOrThrow().second, false)
                    discovery.recordOutcome(cand.keyHash, cand.spec.id, txt.isNotBlank(), lat, 200)
                    if (txt.isNotBlank()) partials += "### Partie ${cIdx + 1}\n$txt"
                }
                if (!chunkFailed && partials.isNotEmpty()) {
                    val synthPrompt = "Synthétise de manière unifiée et complète ces ${partials.size} analyses partielles :\n\n${partials.joinToString("\n\n").take(safeChunkChars)}"
                    val plSyn = buildGeminiPayload(cand.spec, systemInstruction, history, synthPrompt, emptyList(), temperature, false)
                    val rqSyn = Request.Builder()
                        .url("https://generativelanguage.googleapis.com/${cand.spec.apiVersion}/models/${cand.spec.id}:generateContent")
                        .addHeader("x-goog-api-key", cand.apiKey)
                        .post(plSyn.toRequestBody("application/json".toMediaType())).build()
                    val synOut = runCatching { callClient.newCall(rqSyn).execute().use { it.code to it.body?.string().orEmpty() } }.getOrNull()
                    if (synOut != null && synOut.first == 200) {
                        val finalTxt = extractGeminiText(synOut.second, false)
                        if (finalTxt.isNotBlank()) {
                            val keyTag = if (apiKeys.size > 1) " [Clé #${cand.keyIdx + 1}]" else ""
                            return@withContext Result.success(RouterResponse(finalTxt, "${cand.spec.id}$keyTag (${chunks.size} blocs)", webContextUsed = webCtxUsed))
                        }
                    }
                }
                continue
            }

            onProgress?.invoke("Cloud ${cand.spec.id} [Clé #${cand.keyIdx + 1} • ${remRpd} RPD]...")
            val pl = buildGeminiPayload(cand.spec, systemInstruction, history, effectivePrompt, encodedMedia, temperature, jsonOutput)
            val rq = Request.Builder()
                .url("https://generativelanguage.googleapis.com/${cand.spec.apiVersion}/models/${cand.spec.id}:generateContent")
                .addHeader("x-goog-api-key", cand.apiKey)
                .post(pl.toRequestBody("application/json".toMediaType())).build()

            val tCall0 = System.currentTimeMillis()
            val outcome = runCatching { callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() } }
            val callLatMs = (System.currentTimeMillis() - tCall0).coerceAtLeast(1L)
            if (outcome.isFailure) {
                timeoutCount++
                val ex = outcome.exceptionOrNull()
                lastErr = "Réseau/Timeout (${cand.spec.id} [Clé #${cand.keyIdx + 1}]) : ${ex?.message}"
                logger?.error("CloudRouter", lastErr, ex)
                discovery.recordOutcome(cand.keyHash, cand.spec.id, false, callLatMs, 408)
                if (ex is java.net.SocketTimeoutException || ex is java.io.InterruptedIOException) skip503ThisCall += cand.spec.id
                quotaDao.upsert(cand.st.copy(cooldownUntilMs = System.currentTimeMillis() + 20_000L))
                continue
            }

            val (code, rawBody) = outcome.getOrThrow()
            when (code) {
                200 -> {
                    val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                    val text = root?.get("candidates")?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                        ?.mapNotNull { part ->
                            val obj = part.jsonObject
                            if (obj["thought"]?.jsonPrimitive?.booleanOrNull == true) null else obj["text"]?.jsonPrimitive?.contentOrNull
                        }?.joinToString("")?.trim().orEmpty()
                    val clean = if (jsonOutput) text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim() else text
                    if (clean.isNotBlank()) {
                        discovery.recordOutcome(cand.keyHash, cand.spec.id, true, callLatMs, 200)
                        val totalTok = root?.get("usageMetadata")?.jsonObject?.get("totalTokenCount")?.jsonPrimitive?.intOrNull ?: (estInputTokens + 512)
                        quotaDao.upsert(
                            cand.st.copy(
                                pacificDay = ptDay,
                                dailyCount = cand.st.dailyCount + 1,
                                dailyBlocked = false,
                                cooldownUntilMs = 0L,
                                minuteCallsJson = json.encodeToString(cand.hist + QuotaCallEntry(System.currentTimeMillis(), totalTok))
                            )
                        )
                        val keyTag = if (apiKeys.size > 1) " [Clé #${cand.keyIdx + 1}]" else ""
                        return@withContext Result.success(RouterResponse(clean, "${cand.spec.id}$keyTag", webContextUsed = webCtxUsed))
                    } else {
                        lastErr = "Réponse vide (${cand.spec.id} [Clé #${cand.keyIdx + 1}])"
                        logger?.info("CloudRouter", lastErr)
                        if (discovery.getPairHealth(cand.keyHash, cand.spec.id) == true) discovery.invalidateAllCaches()
                    discovery.setPairHealth(cand.keyHash, cand.spec.id, false)
                    }
                }
                else -> {
                    lastErr = "HTTP $code (${cand.spec.id} [Clé #${cand.keyIdx + 1}]) : ${rawBody.take(120)}"
                    logger?.info("CloudRouter", lastErr)
                    discovery.recordOutcome(cand.keyHash, cand.spec.id, false, callLatMs, code)
                    if (code == 503 || code == 404) skip503ThisCall += cand.spec.id
                    val retryMs = parseRetryDelayMs(rawBody) ?: if (code == 503) 10_000L else 12_000L
                    quotaDao.upsert(cand.st.copy(cooldownUntilMs = System.currentTimeMillis() + retryMs))
                }
            }
        }

        if (encodedMedia.isEmpty()) {
            tryGroqTextFallback(systemInstruction, history, effectivePrompt, temperature, jsonOutput, onProgress)?.let { return@withContext it.map { r -> r.copy(webContextUsed = webCtxUsed) } }
        }
        if (allowLocalFallback) {
            onProgress?.invoke("Repli local Gemma 4...")
            return@withContext runLocal(systemInstruction, prompt, keepLocalConversation, media)
        }
        Result.failure(IllegalStateException("Échec Gemini (${apiKeys.size} clés testées) : $lastErr"))
    }


    private suspend fun tryGroqTextFallback(sys: String, history: List<ChatMessageTurn>, prompt: String, temp: Double, jsonOut: Boolean, onProgress: ((String) -> Unit)?): Result<RouterResponse>? {
        val groqKey = vault.getGroqKey().takeIf { it.isNotBlank() } ?: return null
        onProgress?.invoke("Fallback Texte Groq Llama-3.3-70B...")
        val body = buildJsonObject {
            put("model", "llama-3.3-70b-versatile"); put("temperature", temp)
            if (jsonOut) put("response_format", buildJsonObject { put("type", "json_object") })
            put("messages", buildJsonArray {
                if (sys.isNotBlank()) add(buildJsonObject { put("role", "system"); put("content", sys) })
                history.takeLast(12).forEach { h -> add(buildJsonObject { put("role", if (h.role == "model") "assistant" else "user"); put("content", h.text) }) }
                add(buildJsonObject { put("role", "user"); put("content", prompt) })
            })
        }.toString()
        val rq = Request.Builder().url("https://api.groq." + "com/openai/v1/chat/completions").header("Authorization", "Bearer $groqKey").post(body.toRequestBody("application/json".toMediaType())).build()
        val out = runCatching { callClient.newCall(rq).execute().use { r -> if (!r.isSuccessful) null else json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull?.trim() } }.getOrNull()
        return if (!out.isNullOrBlank()) Result.success(RouterResponse(if (jsonOut) out.removePrefix("```json").removePrefix("```").removeSuffix("```").trim() else out, "Groq Llama-3.3-70B")) else null
    }

    suspend fun generateVideoViaAgnes(promptText: String, outDir: File = File(vault.imagesDir().parentFile, "Studio"), onProgress: ((String) -> Unit)? = null): Result<File> = withContext(Dispatchers.IO) {
        val agKey = vault.getAgnesKey().takeIf { it.isNotBlank() } ?: return@withContext Result.failure(IllegalStateException("AGNES_KEY absent dans config_laya.txt"))
        val baseHost = vault.getAgnesBaseUrl().trim().trimEnd('/').ifBlank { "https://apihub.agnes-" + "ai.com" }
        val createUrl = if (baseHost.endsWith("/videos")) baseHost else "$baseHost/v1/videos"
        val cleanPrompt = promptText.replace(Regex("""^(g[eé]n[eè]re|cr[eé]e|fais|produis)[^:]*vid[eé]o[^:]*:\s*""", RegexOption.IGNORE_CASE), "").trim()
        onProgress?.invoke("Création tâche vidéo Agnès 2.5...")
        runCatching {
            val payload = buildJsonObject {
                put("model", "agnes-video-2.5-flash")
                put("mode", "text")
                put("size", "720P")
                put("aspect_ratio", "9:16")
                put("seconds", "5")
                put("n", 1)
                put("prompt", cleanPrompt.take(500))
            }.toString()
            val rq = Request.Builder().url(createUrl).header("Authorization", "Bearer $agKey")
                .post(payload.toRequestBody("application/json".toMediaType())).build()
            var raw = ""
            for (tryIdx in 1..6) {
                val (cCode, cBody) = callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() }
                if (cCode in 200..299) { raw = cBody; break }
                if (cCode == 503 && "video_queue_full" in cBody && tryIdx < 6) {
                    onProgress?.invoke("File GPU Agnès pleine (tentative $tryIdx/6)...")
                    delay(5_000L)
                    continue
                }
                error("Agnès HTTP $cCode: ${cBody.take(120)}")
            }
            val root = json.parseToJsonElement(raw).jsonObject
            var vUrl = Regex("""https://[^"'\s]+\.(?:mp4|webm|mov)[^"'\s]*""").find(raw)?.value
                ?: root["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") }
            if (vUrl.isNullOrBlank()) {
                val vidId = root["video_id"]?.jsonPrimitive?.contentOrNull
                    ?: root["id"]?.jsonPrimitive?.contentOrNull
                    ?: error("video_id absent: ${raw.take(140)}")
                val pollBase = baseHost.removeSuffix("/v1/videos").removeSuffix("/v1")
                val pollUrl = "$pollBase/agnesapi?video_id=${URLEncoder.encode(vidId, "UTF-8")}&model_name=agnes-video-2.5-flash"
                for (attempt in 1..45) {
                    delay(3_000L)
                    onProgress?.invoke("Rendu vidéo Agnès 2.5 (${attempt * 3}s)...")
                    val stRaw = webClient.newCall(Request.Builder().url(pollUrl).header("Authorization", "Bearer $agKey").build())
                        .execute().use { if (!it.isSuccessful) "" else it.body?.string().orEmpty() }
                    if (stRaw.isBlank()) continue
                    val stObj = runCatching { json.parseToJsonElement(stRaw).jsonObject }.getOrNull() ?: continue
                    val status = stObj["status"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                    if (status == "failed" || status == "error") error("Agnès génération échouée: ${stRaw.take(120)}")
                    val candUrl = stObj["url"]?.jsonPrimitive?.contentOrNull
                        ?: stObj["video_url"]?.jsonPrimitive?.contentOrNull
                        ?: Regex("""https://[^"'\s]+\.(?:mp4|webm|mov)[^"'\s]*""").find(stRaw)?.value
                    if (status == "completed" && !candUrl.isNullOrBlank()) {
                        vUrl = candUrl
                        break
                    }
                }
            }
            val finalUrl = vUrl ?: error("Timeout vidéo Agnès IA (>2 min)")
            onProgress?.invoke("Téléchargement MP4 Agnès IA...")
            val bytes = callClient.newCall(Request.Builder().url(finalUrl).build()).execute().use {
                if (!it.isSuccessful) error("DL MP4 HTTP ${it.code}"); it.body?.bytes() ?: error("MP4 vide")
            }
            outDir.mkdirs()
            File(outDir, "agnes_${System.currentTimeMillis() / 1000}.mp4").apply { writeBytes(bytes) }
        }
    }

    private fun isVideoGenerationIntent(prompt: String): Boolean {
        val rx = Regex("""\b(g[eé]n[eè]re|cr[eé]e|fais|produis|r[eé]alise|generate|create|make)\b.{0,35}\b(vid[eé]o|clip|animation|s[eé]quence vid[eé]o|video)\b""", RegexOption.IGNORE_CASE)
        return rx.containsMatchIn(prompt)
    }

    private fun isImageGenerationIntent(prompt: String): Boolean {
        val rx = Regex(
            """\b(g[eé]n[eè]re|cr[eé]e|dessine|fais|produis|illustre|generate|draw|create)\b.{0,35}\b(image|photo|illustration|dessin|logo|tableau|portrait|affiche|picture|visuel)\b""",
            RegexOption.IGNORE_CASE
        )
        return rx.containsMatchIn(prompt) || prompt.trim().lowercase().startsWith("dessine ")
    }

    private fun isTtsAudioIntent(prompt: String): Boolean {
        val rx = Regex(
            """\b(g[eé]n[eè]re|cr[eé]e|fais|produis)\b.{0,30}\b(audio|voix|vocal|wav|tts|podcast)\b""",
            RegexOption.IGNORE_CASE
        )
        return rx.containsMatchIn(prompt)
    }

    private suspend fun generateAudioViaCloud(
        apiKeys: List<String>,
        ptDay: String,
        prompt: String,
        onProgress: ((String) -> Unit)?
    ): Result<RouterResponse>? {
        val candidates = apiKeys.flatMapIndexed { kIdx, apiKey ->
            val kh = sha8(apiKey)
            discovery.discoverByNature(apiKey, ModelNature.TTS_AUDIO, keyHash = kh).map { Triple(kIdx, apiKey, it) }
        }.sortedByDescending { (_, key, spec) -> spec.dynamicScore + (if (discovery.getPairHealth(sha8(key), spec.id) == true) 500.0 else 0.0) }

        if (candidates.isEmpty()) return null
        val fullScript = prompt.replace(Regex("""^(g[eé]n[eè]re|cr[eé]e|fais|produis)[^:]*:\s*""", RegexOption.IGNORE_CASE), "").trim()
        // Decoupage intelligent en blocs pleins de ~5200 caracteres (~7800 tokens max, 0 gaspillage de quota RPD)
        val chunks = mutableListOf<String>()
        var rem = fullScript
        while (rem.length > 5200) {
            val cut = rem.lastIndexOf('.', 5200).takeIf { it > 2500 } ?: rem.lastIndexOf(' ', 5200).takeIf { it > 2500 } ?: 5200
            chunks += rem.substring(0, cut + 1).trim()
            rem = rem.substring(cut + 1).trim()
        }
        if (rem.isNotBlank()) chunks += rem
        val cleanScript = chunks.firstOrNull().orEmpty()

        for ((kIdx, apiKey, spec) in candidates) {
            val kh = sha8(apiKey)
            onProgress?.invoke("Synthèse audio (${spec.id} [Clé #${kIdx + 1}])...")
            val pl = buildJsonObject {
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray { add(buildJsonObject { put("text", cleanScript) }) })
                    })
                })
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                    put("speechConfig", buildJsonObject {
                        put("voiceConfig", buildJsonObject {
                            put("prebuiltVoiceConfig", buildJsonObject {
                                put("voiceName", vault.getTtsVoiceName())
                            })
                        })
                    })
                })
            }.toString()

            val rq = Request.Builder()
                .url("https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent")
                .addHeader("x-goog-api-key", apiKey)
                .post(pl.toRequestBody("application/json".toMediaType())).build()

            val res = runCatching { callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() } }
            if (res.isFailure) continue
            val (code, rawBody) = res.getOrThrow()
            if (code == 200) {
                val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                val inline = root?.get("candidates")?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("content")?.jsonObject?.get("parts")?.jsonArray?.firstOrNull()?.jsonObject?.get("inlineData")?.jsonObject
                val b64 = inline?.get("data")?.jsonPrimitive?.contentOrNull
                if (!b64.isNullOrBlank()) {
                    val outFile = File(vault.audioDir(), "tts_${System.currentTimeMillis() / 1000}.wav")
                    outFile.writeBytes(Base64.decode(b64, Base64.DEFAULT))
                    discovery.setPairHealth(kh, spec.id, true)
                    return Result.success(
                        RouterResponse(
                            text = "Audio généré dans `Download/LayaOmni/Audio/${outFile.name}` via **${spec.id}**.",
                            modelUsed = "${spec.id} [Clé #${kIdx + 1}]",
                            generatedAudioPath = outFile.absolutePath
                        )
                    )
                }
            } else {
                discovery.setPairHealth(kh, spec.id, false)
            }
        }
        return null
    }

    private suspend fun generateImageViaCloud(
        apiKeys: List<String>,
        ptDay: String,
        prompt: String,
        onProgress: ((String) -> Unit)?
    ): Result<RouterResponse>? {
        // 1. Priorite absolue : tester TOUTES les cles (notamment early-bird) et TOUS les modeles Image Google sans quarantaine
        val perKey = apiKeys.mapIndexed { kIdx, key ->
            val kh = sha8(key)
            Triple(kIdx, key, discovery.discoverByNature(key, ModelNature.IMAGE_GEN, keyHash = kh))
        }
        val maxM = perKey.maxOfOrNull { it.third.size } ?: 0
        var lastImgErr = "Google Image en cooldown quota (429)"
        val hasFastImageKey = vault.getCfApiToken().isNotBlank() || vault.getFalKey().isNotBlank() || vault.getSegmindKey().isNotBlank()
        if (!hasFastImageKey && System.currentTimeMillis() >= googleImageCooldownUntil) {
            googleImageCooldownUntil = System.currentTimeMillis() + 600_000L
            for (mIdx in 0 until maxM) {
            for ((kIdx, apiKey, list) in perKey) {
                if (mIdx >= list.size) continue
                val spec = list[mIdx]
                val kh = sha8(apiKey)
                if (discovery.getPairHealth(kh, spec.id) == false) continue

                onProgress?.invoke("Image Google (${spec.id} [Clé #${kIdx + 1}])...")
                val pl = buildJsonObject {
                    put("contents", buildJsonArray {
                        add(buildJsonObject {
                            put("role", "user")
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", prompt) }) })
                        })
                    })
                    put("generationConfig", buildJsonObject {
                        put("responseModalities", buildJsonArray { add(JsonPrimitive("IMAGE")); add(JsonPrimitive("TEXT")) })
                    })
                }.toString()

                val rq = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent")
                    .addHeader("x-goog-api-key", apiKey)
                    .post(pl.toRequestBody("application/json".toMediaType())).build()

                val res = runCatching { callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() } }
                if (res.isFailure) continue
                val (code, rawBody) = res.getOrThrow()
                if (code == 200) {
                    val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                    val parts = root?.get("candidates")?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray.orEmpty()
                    var savedPath: String? = null
                    val textSb = StringBuilder()
                    for (p in parts) {
                        val obj = p.jsonObject
                        obj["text"]?.jsonPrimitive?.contentOrNull?.let { textSb.append(it).append('\n') }
                        val inline = obj["inlineData"]?.jsonObject
                        val b64 = inline?.get("data")?.jsonPrimitive?.contentOrNull
                        val mime = inline?.get("mimeType")?.jsonPrimitive?.contentOrNull ?: "image/png"
                        if (!b64.isNullOrBlank()) {
                            val ext = if ("jpeg" in mime || "jpg" in mime) "jpg" else "png"
                            val outFile = File(vault.imagesDir(), "img_${System.currentTimeMillis() / 1000}.$ext")
                            outFile.writeBytes(Base64.decode(b64, Base64.DEFAULT))
                            savedPath = outFile.absolutePath
                        }
                    }
                    if (savedPath != null) {
                        discovery.setPairHealth(kh, spec.id, true)
                        return Result.success(
                            RouterResponse(
                                text = textSb.toString().trim().ifBlank { "Image générée dans Download/LayaOmni/Images/${File(savedPath).name}" },
                                modelUsed = "${spec.id} [Clé #${kIdx + 1}]",
                                generatedImagePath = savedPath
                            )
                        )
                    }
                } else {
                    lastImgErr = "HTTP $code (${spec.id} [Clé #${kIdx + 1}])"
                    logger?.info("ImageRouter", lastImgErr)
                    discovery.setPairHealth(kh, spec.id, false)
                }
            }
        }

            googleImageCooldownUntil = System.currentTimeMillis() + 600_000L
        }

        // 2. Tourniquet parallele 8 moteurs gratuits (6 Spaces HF + Pollinations Sana + AI Horde)
        onProgress?.invoke("Optimisation du prompt visuel...")
        val cleanUserP = prompt.replace(Regex("""^g[eé]n[eè]re\s+une\s+image\s*:\s*""", RegexOption.IGNORE_CASE), "").trim()
        val alreadyEnglish = Regex("""\b(the|and|with|cinematic|dramatic|detailed|lighting|scene|dragon|medieval|8k|photorealistic)\b""", RegexOption.IGNORE_CASE).containsMatchIn(cleanUserP)
        val refinedPrompt = if (alreadyEnglish) cleanUserP else (refineVisualPromptViaGoogleText(apiKeys, ptDay, cleanUserP) ?: cleanUserP)
        val isFantasy = Regex("""\b(dragon|graoully|monster|myth|legend|medieval|fantasy|knight|cathedral|magic|demon|castle)\b""", RegexOption.IGNORE_CASE).containsMatchIn("$prompt $refinedPrompt")
        val isPhotoReal = !isFantasy && Regex("""\b(voiture|car|auto|moto|avion|renard|fox|animal|chien|chat|cheval|oiseau|loup|paysage|for[êe]t|montagne|mer|plage|produit|objet|photo|r[eé]aliste|photorealistic)\b""", RegexOption.IGNORE_CASE).containsMatchIn("$prompt $refinedPrompt")

        val paidFreeEngines = buildList {
            if (vault.getCfApiToken().isNotBlank()) add("CF_FLUX")
            if (vault.getFalKey().isNotBlank()) add("FAL_FLUX")
            if (vault.getSegmindKey().isNotBlank()) add("SEGMIND_FLUX")
            if (vault.getHfTokens().isNotEmpty()) add("HF_API_FLUX")
        }
        val baseEngines = if (isPhotoReal) {
            listOf("POLLI_SANA", "HF_FLUX_SCHNELL", "AI_HORDE", "HF_SD35", "HF_FLUX_DEV", "HF_QWEN_IMAGE")
        } else {
            listOf("POLLI_SANA", "HF_FLUX_SCHNELL", "HF_SD35", "HF_FLUX_MERGED", "AI_HORDE", "HF_FLUX_DEV")
        }
        val allEngines = paidFreeEngines + baseEngines
        val providersOrder = allEngines
        val errors = mutableListOf<String>()
        for (prov in providersOrder) {
            val genRes = dispatchSingleImageEngine(prov, refinedPrompt, isPhotoReal, onProgress)
            if (genRes.isSuccess) {
                val (label, file) = genRes.getOrThrow()
                return Result.success(RouterResponse("Image générée dans `Download/LayaOmni/Images/${file.name}` *(via $label)*.", label, file.absolutePath))
            }
            val errMsg = "$prov(${genRes.exceptionOrNull()?.message})"; errors += errMsg; logger?.info("ImageRouter", errMsg)
        }
        return Result.failure(IllegalStateException("Échec 9 générateurs : ${errors.joinToString(" | ")}"))
    }

    private suspend fun dispatchSingleImageEngine(prov: String, prompt: String, isPhoto: Boolean, onProgress: ((String) -> Unit)?): Result<Pair<String, File>> {
        val sd = (System.currentTimeMillis() % 2147483647L).toInt()
        val tx = prompt.take(380)
        return when (prov) {
            "CF_FLUX" -> { onProgress?.invoke("Cloudflare FLUX.1..."); generateViaCloudflare(tx).map { "Cloudflare FLUX.1" to it } }
            "FAL_FLUX" -> { onProgress?.invoke("Fal.ai FLUX.1..."); generateViaFal(tx).map { "Fal.ai FLUX.1" to it } }
            "SEGMIND_FLUX" -> { onProgress?.invoke("Segmind FLUX.1..."); generateViaSegmind(tx).map { "Segmind FLUX.1" to it } }
            "HF_API_FLUX" -> { onProgress?.invoke("HF Inference FLUX.1..."); generateViaHfInference(tx).map { "HF Inference FLUX.1" to it } }
            "HF_FLUX_SCHNELL" -> { onProgress?.invoke("HF FLUX.1-schnell..."); callGradioInfer("black-forest-labs-flux-1-schnell", "/infer", "flux_s", buildJsonArray { add(JsonPrimitive(tx)); add(JsonPrimitive(sd)); add(JsonPrimitive(true)); add(JsonPrimitive(768)); add(JsonPrimitive(768)); add(JsonPrimitive(4)) }).map { "HF FLUX.1-schnell" to it } }
            "HF_SD35" -> { onProgress?.invoke("HF SD 3.5 Turbo..."); callGradioInfer("stabilityai-stable-diffusion-3-5-large-turbo", "/infer", "sd35", buildJsonArray { add(JsonPrimitive(tx)); add(JsonPrimitive("")); add(JsonPrimitive(sd)); add(JsonPrimitive(true)); add(JsonPrimitive(768)); add(JsonPrimitive(768)); add(JsonPrimitive(0.0)); add(JsonPrimitive(4)) }).map { "HF SD 3.5 Turbo" to it } }
            "HF_FLUX_MERGED" -> { onProgress?.invoke("HF FLUX.1-merged..."); callGradioInfer("multimodalart-flux-1-merged", "/infer", "flux_m", buildJsonArray { add(JsonPrimitive(tx)); add(JsonPrimitive(sd)); add(JsonPrimitive(true)); add(JsonPrimitive(768)); add(JsonPrimitive(768)); add(JsonPrimitive(3.5)); add(JsonPrimitive(8)) }).map { "HF FLUX.1-merged" to it } }
            "HF_FLUX_DEV" -> { onProgress?.invoke("HF FLUX.1-dev..."); callGradioInfer("black-forest-labs-flux-1-dev", "/infer", "flux_d", buildJsonArray { add(JsonPrimitive(tx)); add(JsonPrimitive(sd)); add(JsonPrimitive(true)); add(JsonPrimitive(768)); add(JsonPrimitive(768)); add(JsonPrimitive(3.5)); add(JsonPrimitive(20)) }).map { "HF FLUX.1-dev" to it } }
            "HF_Z_IMAGE" -> { onProgress?.invoke("HF Z-Image-Turbo..."); callGradioInfer("tongyi-mai-z-image-turbo", "/generate", "z_img", buildJsonArray { add(JsonPrimitive(tx)); add(JsonPrimitive("1024x1024 ( 1:1 )")); add(JsonPrimitive(sd)); add(JsonPrimitive(8)); add(JsonPrimitive(3.0)); add(JsonPrimitive(true)); add(buildJsonArray {}) }).map { "HF Z-Image-Turbo" to it } }
            "HF_QWEN_IMAGE" -> { onProgress?.invoke("HF Qwen-Image..."); callGradioInfer("qwen-qwen-image", "/infer", "qwen", buildJsonArray { add(JsonPrimitive(tx)); add(JsonPrimitive(sd)); add(JsonPrimitive(true)); add(JsonPrimitive("1:1")); add(JsonPrimitive(4.0)); add(JsonPrimitive(24)); add(JsonPrimitive(true)) }).map { "HF Qwen-Image" to it } }
            "POLLI_SANA" -> polliMutex.withLock {
                val pm = "flux"
                val w = (lastPollinationsCallMs + 5_500L - System.currentTimeMillis()).coerceAtLeast(0L)
                if (w > 0L) delay(w); lastPollinationsCallMs = System.currentTimeMillis()
                onProgress?.invoke("Pollinations ($pm)...")
                val url = "https://gen." + "pollinations.ai/image/${URLEncoder.encode(prompt.take(350), "UTF-8")}?model=flux&width=768&height=768&seed=${sd % 999999}&nologo=true"
                runCatching {
                    callClient.newCall(Request.Builder().url(url).header("User-Agent", "LayaOmni/1.0").apply { vault.getPollinationsKey().takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") } }.build()).execute().use { r ->
                        if (!r.isSuccessful) error("HTTP ${r.code}")
                        val b = r.body?.bytes() ?: error("Vide"); if (b.size < 1500) error("Petit")
                        "Pollinations $pm" to File(vault.imagesDir(), "img_${System.currentTimeMillis()}_$pm.jpg").apply { writeBytes(b) }
                    }
                }
            }
            else -> hordeMutex.withLock { onProgress?.invoke("AI Horde HD..."); generateViaAiHorde(prompt, photoStyle = isPhoto).map { "AI Horde HD" to it } }
        }
    }

    private fun discoverPollinationsModels(): List<String> {
        val now = System.currentTimeMillis()
        if (now - cachedPollinationsModels.first < 300_000L && cachedPollinationsModels.second.isNotEmpty()) return cachedPollinationsModels.second
        val f = runCatching {
            webClient.newCall(Request.Builder().url("https://image." + "pollinations.ai/models").header("User-Agent", "LayaOmni/1.0").build()).execute().use { r ->
                if (!r.isSuccessful) emptyList() else json.parseToJsonElement(r.body?.string().orEmpty()).jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }.filter { it.isNotBlank() }
            }
        }.getOrDefault(emptyList())
        if (f.isNotEmpty()) cachedPollinationsModels = now to f
        return cachedPollinationsModels.second
    }

    private suspend fun callGradioInfer(sub: String, ep: String, tag: String, dataArray: JsonArray): Result<File> = hfSpaceMutex.withLock { runCatching {
        val base = "https://$sub." + "hf.space"; val cleanEp = ep.trimStart('/'); val hfTok = vault.getHfTokens().randomOrNull()
        val callRaw = callClient.newCall(Request.Builder().url("$base/gradio_api/call/$cleanEp").header("User-Agent", "LayaOmni/1.0").apply { if (!hfTok.isNullOrBlank()) header("Authorization", "Bearer $hfTok") }.post(buildJsonObject { put("data", dataArray) }.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { if (!it.isSuccessful) error("$tag HTTP ${it.code}"); it.body?.string().orEmpty() }
        val eid = json.parseToJsonElement(callRaw).jsonObject["event_id"]?.jsonPrimitive?.contentOrNull ?: error("$tag eid")
        val sse = callClient.newCall(Request.Builder().url("$base/gradio_api/call/$cleanEp/$eid").header("User-Agent", "LayaOmni/1.0").apply { if (!hfTok.isNullOrBlank()) header("Authorization", "Bearer $hfTok") }.build()).execute().use { if (!it.isSuccessful) error("$tag SSE ${it.code}"); it.body?.string().orEmpty() }
        if ("event: error" in sse) error("$tag ZeroGPU/Queue")
        val u = Regex("""https://[^"'\s]+\.(?:webp|png|jpg|jpeg)""").find(sse)?.value ?: Regex(""""url"\s*:\s*"([^"]+)"""").find(sse)?.groupValues?.get(1) ?: error("$tag url")
        val full = when {
            u.startsWith("http") -> u
            u.startsWith("/gradio_api/") || u.startsWith("gradio_api/") -> "$base/${u.trimStart('/')}"
            u.startsWith("/file=") -> "$base/gradio_api$u"
            else -> "$base/gradio_api/file=${u.trimStart('/')}"
        }
        val b = callClient.newCall(Request.Builder().url(full).build()).execute().use { if (!it.isSuccessful) error("$tag dl"); it.body?.bytes() ?: error("$tag vide") }
        if (b.size < 1500) error("$tag petit")
        File(vault.imagesDir(), "img_${System.currentTimeMillis()}_$tag.webp").apply { writeBytes(b) }
    } }

    private fun resolveCloudflareAccountId(token: String): String {
        vault.getCfAccountId().takeIf { it.isNotBlank() }?.let { return it }
        cachedCfAccountId.takeIf { it.isNotBlank() }?.let { return it }
        val raw = webClient.newCall(Request.Builder().url("https://api.cloudflare." + "com/client/v4/accounts").header("Authorization", "Bearer $token").build()).execute().use {
            if (!it.isSuccessful) error("CF Acc HTTP ${it.code}"); it.body?.string().orEmpty()
        }
        return (json.parseToJsonElement(raw).jsonObject["result"]?.jsonArray?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull ?: error("CF ID")).also { cachedCfAccountId = it }
    }

    private suspend fun generateViaCloudflare(promptText: String): Result<File> = runCatching {
        val tok = vault.getCfApiToken().takeIf { it.isNotBlank() } ?: error("CF_API_TOKEN absent")
        val accId = resolveCloudflareAccountId(tok)
        val url = "https://api.cloudflare." + "com/client/v4/accounts/$accId/ai/run/@cf/black-forest-labs/flux-1-schnell"
        val raw = callClient.newCall(Request.Builder().url(url).header("Authorization", "Bearer $tok").post(buildJsonObject { put("prompt", promptText); put("num_steps", 4) }.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { if (!it.isSuccessful) error("CF ${it.code}"); it.body?.string().orEmpty() }
        val b = Base64.decode(json.parseToJsonElement(raw).jsonObject["result"]?.jsonObject?.get("image")?.jsonPrimitive?.contentOrNull ?: error("CF img"), Base64.DEFAULT)
        if (b.size < 1500) error("CF vide")
        File(vault.imagesDir(), "img_${System.currentTimeMillis()}_cf.jpg").apply { writeBytes(b) }
    }

    private suspend fun generateViaFal(promptText: String): Result<File> = runCatching {
        val fk = vault.getFalKey().takeIf { it.isNotBlank() } ?: error("FAL_KEY absent")
        val raw = callClient.newCall(Request.Builder().url("https://fal." + "run/fal-ai/flux/schnell").header("Authorization", "Key $fk").post(buildJsonObject { put("prompt", promptText); put("image_size", "square_hd"); put("num_inference_steps", 4) }.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { if (!it.isSuccessful) error("Fal ${it.code}"); it.body?.string().orEmpty() }
        val u = json.parseToJsonElement(raw).jsonObject["images"]?.jsonArray?.firstOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull ?: error("Fal url")
        val b = callClient.newCall(Request.Builder().url(u).build()).execute().use { if (!it.isSuccessful) error("Fal dl"); it.body?.bytes() ?: error("Fal vide") }
        if (b.size < 1500) error("Fal petit")
        File(vault.imagesDir(), "img_${System.currentTimeMillis()}_fal.jpg").apply { writeBytes(b) }
    }

    private suspend fun generateViaSegmind(promptText: String): Result<File> = runCatching {
        val sk = vault.getSegmindKey().takeIf { it.isNotBlank() } ?: error("SEGMIND_KEY absent")
        val b = callClient.newCall(Request.Builder().url("https://api.segmind." + "com/v1/flux-schnell").header("x-api-key", sk).header("Accept", "image/*").post(buildJsonObject { put("prompt", promptText); put("steps", 4); put("width", 768); put("height", 768); put("base64", false) }.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { if (!it.isSuccessful) error("Seg ${it.code}"); it.body?.bytes() ?: error("Seg vide") }
        if (b.size < 1500) error("Seg petit")
        File(vault.imagesDir(), "img_${System.currentTimeMillis()}_seg.jpg").apply { writeBytes(b) }
    }

    private suspend fun generateViaHfInference(promptText: String): Result<File> = runCatching {
        val tok = vault.getHfTokens().firstOrNull() ?: error("HF_TOKENS absent")
        val raw = callClient.newCall(Request.Builder().url("https://router.huggingface." + "co/nscale/v1/images/generations").header("Authorization", "Bearer $tok").post(buildJsonObject { put("model", "black-forest-labs/FLUX.1-schnell"); put("prompt", promptText); put("response_format", "b64_json") }.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { if (!it.isSuccessful) error("HF API ${it.code}"); it.body?.string().orEmpty() }
        val b64 = json.parseToJsonElement(raw).jsonObject["data"]?.jsonArray?.firstOrNull()?.jsonObject?.get("b64_json")?.jsonPrimitive?.contentOrNull ?: error("HF b64 absent")
        val b = Base64.decode(b64, Base64.DEFAULT)
        if (b.size < 1500) error("HF petit")
        File(vault.imagesDir(), "img_${System.currentTimeMillis()}_hfapi.jpg").apply { writeBytes(b) }
    }

    private suspend fun refineVisualPromptViaGoogleText(apiKeys: List<String>, ptDay: String, userPrompt: String): String? {
        for (key in apiKeys) {
            val textModel = discovery.discoverGeminiModels(key, preferQuality = false, keyHash = sha8(key)).firstOrNull() ?: continue
            val pl = buildJsonObject {
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject {
                                put("text", "Translate this image description literally into English, keeping the exact subject, animal, colors and setting (max 30 words, no quotes): $userPrompt")
                            })
                        })
                    })
                })
                put("generationConfig", buildJsonObject { put("maxOutputTokens", 80) })
            }.toString()
            val rq = Request.Builder()
                .url("https://generativelanguage.googleapis.com/${textModel.apiVersion}/models/${textModel.id}:generateContent")
                .addHeader("x-goog-api-key", key)
                .post(pl.toRequestBody("application/json".toMediaType())).build()
            val txt = runCatching {
                webClient.newCall(rq).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["candidates"]
                        ?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")
                        ?.jsonArray?.lastOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull?.trim()
                }
            }.getOrNull()?.takeIf { it.isNotBlank() }
            if (txt != null) return txt
        }
        return null
    }

    private data class OrchestratorDecision(val nature: ModelNature, val complexity: String, val skillId: String? = null, val needsWeb: Boolean = false, val preSkillId: String? = null)

    private suspend fun generateViaAiHorde(promptText: String, photoStyle: Boolean = false): Result<File> = runCatching {
        val reqBody = buildJsonObject {
            put("prompt", if (photoStyle) "${promptText.take(360)}, photorealistic, 8k uhd, sharp focus" else promptText.take(400))
            if (photoStyle) put("models", buildJsonArray { add(JsonPrimitive("AlbedoBase XL (SDXL)")); add(JsonPrimitive("Deliberate")) })
            put("params", buildJsonObject { put("width", 512); put("height", 512); put("steps", 18) })
        }.toString()
        val submitReq = Request.Builder()
            .url("https://aihorde.net/api/v2/generate/async")
            .addHeader("apikey", vault.getHordeKey())
            .addHeader("Client-Agent", "LayaOmni:3.3:android")
            .post(reqBody.toRequestBody("application/json".toMediaType())).build()
        val idJson = callClient.newCall(submitReq).execute().use { if (!it.isSuccessful) error("Horde HTTP ${it.code}"); it.body?.string().orEmpty() }
        val jobId = json.parseToJsonElement(idJson).jsonObject["id"]?.jsonPrimitive?.contentOrNull ?: error("Horde ID absent")
        for (i in 1..20) {
            delay(2_000L)
            val chk = webClient.newCall(Request.Builder().url("https://aihorde.net/api/v2/generate/check/$jobId").build())
                .execute().use { it.body?.string().orEmpty() }
            if (runCatching { json.parseToJsonElement(chk).jsonObject["done"]?.jsonPrimitive?.booleanOrNull == true }.getOrDefault(false)) break
        }
        val stRaw = callClient.newCall(Request.Builder().url("https://aihorde.net/api/v2/generate/status/$jobId").build())
            .execute().use { it.body?.string().orEmpty() }
        val imgUrl = json.parseToJsonElement(stRaw).jsonObject["generations"]?.jsonArray?.firstOrNull()?.jsonObject?.get("img")?.jsonPrimitive?.contentOrNull
            ?: error("Aucune image retournée par AI Horde")
        val bytes = callClient.newCall(Request.Builder().url(imgUrl).build()).execute().use { it.body?.bytes() ?: error("Téléchargement vide") }
        File(vault.imagesDir(), "img_${System.currentTimeMillis() / 1000}.webp").apply { writeBytes(bytes) }
    }

    private suspend fun classifyWithChosenOrchestrator(apiKeys: List<String>, chosenModelId: String, prompt: String, hasMedia: Boolean, routableTools: List<RoutableToolSpec> = emptyList()): OrchestratorDecision {
        val fastClient = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(7, TimeUnit.SECONDS).build()
        for (key in apiKeys) {
            val kh = sha8(key)
            val all = discovery.discoverAllModels(key)
            val routerSpec = all.firstOrNull { it.id.equals(chosenModelId, ignoreCase = true) } ?: continue
            if (discovery.getPairHealth(kh, routerSpec.id) == false) continue

            // Branche native API Decisions (createDecision : gemini-decision-1, ~300ms, 0 token de sortie)
            if (routerSpec.nature == ModelNature.DECISION || "createDecision" in routerSpec.supportedMethods) {
                val pl = buildJsonObject {
                    put("model", routerSpec.id)
                    put("input", prompt.take(2000))
                    put("questions", buildJsonObject {
                        put("nature", buildJsonObject {
                            put("type", "choice")
                            put("instructions", "Which capability should handle this user message?")
                            put("criteria", buildJsonObject {
                                put("TEXT_CHAT", "Normal question, greeting, explanation, coding, math, translation, conversation.")
                                put("IMAGE_GEN", "User explicitly asks to draw, paint or generate a static image, photo or logo.")
                                put("VIDEO_GEN", "User explicitly asks to generate, create or render a video, animation or clip.")
                                put("TTS_AUDIO", "User asks to generate a spoken audio or voice file.")
                                put("CREATE_TOOL", "User wants the AI to build, learn or acquire a new reusable tool, workflow, tracker or capability.")
                                put("MODIFY_TOOL", "User wants to edit, improve, fix or customize an existing tool or skill.")
                                if (!hasMedia) {
                                    if (routableTools.isNotEmpty()) {
                                        routableTools.take(28).forEach { tool ->
                                            put("SKILL_${tool.id}", "${tool.name} : ${tool.description.take(120)}")
                                        }
                                    } else {
                                        put("SKILL_weather_now", "User asks for current weather or forecast of a city.")
                                        put("SKILL_web_scrape", "User gives an http/https URL and asks to extract or read its page.")
                                        put("SKILL_medical_fts_lookup", "User asks for medical encyclopedia lookup of a disease or symptoms offline.")
                                    }
                                }
                            })
                        })
                        put("complexity", buildJsonObject {
                            put("type", "choice")
                            put("instructions", "How complex is this request?")
                            put("criteria", buildJsonObject {
                                put("TRIVIAL", "Greeting, thanks, tiny 1-line check or simple acknowledgement.")
                                put("SIMPLE", "General everyday question, short summary or straightforward explanation.")
                                put("COMPLEX", "Advanced technical, scientific, coding, math or multi-step architecture.")
                            })
                        })
                        put("needs_web", buildJsonObject {
                            put("type", "choice")
                            put("instructions", "Does this message need live internet web search?")
                            put("criteria", buildJsonObject {
                                put("WEB_NO", "Greeting, pure chat, coding, math, analyzing attached files/images, or timeless general knowledge.")
                                put("WEB_YES", "Needs recent 2026 facts, current news, live product comparisons/prices or online lookup.")
                            })
                        })
                        put("needs_files", buildJsonObject {
                            put("type", "choice")
                            put("instructions", "Is the user explicitly asking to inspect, list, read, rename or edit one of THEIR OWN saved local files/folders inside LayaOmni workspace (NOT asking a general coding/theory question about how files work)?")
                            put("criteria", buildJsonObject {
                                put("FILE_NO", "General question, programming how-to, concept explanation, or no personal LayaOmni local file operation requested.")
                                put("FILE_YES", "Explicit request to read, list, find, rename or edit an actual saved file/folder inside LayaOmni.")
                            })
                        })
                    })
                }.toString()

                val rq = Request.Builder()
                    .url(discovery.decisionUrlFor(routerSpec.apiVersion))
                    .addHeader("x-goog-api-key", key)
                    .post(pl.toRequestBody("application/json".toMediaType())).build()

                val parsed = runCatching {
                    fastClient.newCall(rq).execute().use { resp ->
                        if (!resp.isSuccessful) null
                        else json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["answers"]?.jsonObject
                    }
                }.getOrNull()

                if (parsed != null) {
                    discovery.setPairHealth(kh, routerSpec.id, true)
                    val natStr = parsed["nature"]?.jsonObject?.get("choice")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val compStr = parsed["complexity"]?.jsonObject?.get("choice")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val webStr = parsed["needs_web"]?.jsonObject?.get("choice")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val skillId = when {
                        hasMedia -> null
                        natStr.startsWith("SKILL_") -> natStr.removePrefix("SKILL_")
                        natStr == "TOOL_WEATHER" -> "weather_now"
                        natStr == "TOOL_WEB_SCRAPE" -> "web_scrape"
                        natStr == "TOOL_MEDICAL" -> "medical_fts_lookup"
                        else -> null
                    }
                    val nat = when (natStr) {
                        "IMAGE_GEN" -> ModelNature.IMAGE_GEN
                        "VIDEO_GEN" -> return OrchestratorDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__VIDEO_GEN__")
                        "TTS_AUDIO" -> ModelNature.TTS_AUDIO
                        "CREATE_TOOL" -> return OrchestratorDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__CREATE_TOOL__")
                        "MODIFY_TOOL" -> return OrchestratorDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__MODIFY_TOOL__")
                        else -> ModelNature.TEXT_CHAT
                    }
                    val comp = when (compStr) {
                        "TRIVIAL", "COMPLEX" -> compStr
                        else -> "SIMPLE"
                    }
                    val fileStr = parsed["needs_files"]?.jsonObject?.get("choice")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val effectiveSkillId = if (skillId == "weather_now") null else skillId
                    val preSkill = when {
                        !hasMedia && skillId == "weather_now" -> "weather_now"
                        !hasMedia && effectiveSkillId == null && fileStr == "FILE_YES" -> "laya_files"
                        else -> null
                    }
                    val needsWeb = (webStr == "WEB_YES") && !hasMedia && comp != "TRIVIAL" && preSkill == null
                    return OrchestratorDecision(nat, comp, effectiveSkillId, needsWeb, preSkill)
                }
                continue
            }

            // Branche standard generateContent pour tout autre modele choisi comme orchestrateur
            val allByNature = all.groupBy { it.nature }
            val table = buildString {
                allByNature.forEach { (nat, list) ->
                    append("- ${nat.name} : ${list.map { it.id }.take(3).joinToString(", ")}\n")
                }
            }
            val pl = buildJsonObject {
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject {
                                put("text", """Ne réponds PAS à la question. Choisis depuis ce tableau dynamique :
$table
JSON strict 1 ligne : {"nature":"TEXT_CHAT|IMAGE_GEN|TTS_AUDIO|CREATE_TOOL|MODIFY_TOOL","complexity":"TRIVIAL|SIMPLE|COMPLEX"}
Question : ${prompt.take(450)}""")
                            })
                        })
                    })
                })
                put("generationConfig", buildJsonObject { put("maxOutputTokens", 36) })
            }.toString()

            val rq = Request.Builder()
                .url("https://generativelanguage.googleapis.com/${routerSpec.apiVersion}/models/${routerSpec.id}:generateContent")
                .addHeader("x-goog-api-key", key)
                .post(pl.toRequestBody("application/json".toMediaType())).build()

            val raw = runCatching {
                fastClient.newCall(rq).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["candidates"]
                        ?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")
                        ?.jsonArray?.lastOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                }
            }.getOrNull().orEmpty()

            if (raw.isNotBlank()) {
                val up = raw.uppercase()
                val nat = when {
                    "IMAGE_GEN" in up -> ModelNature.IMAGE_GEN
                    "CREATE_TOOL" in up -> return OrchestratorDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__CREATE_TOOL__")
                    "MODIFY_TOOL" in up -> return OrchestratorDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__MODIFY_TOOL__")
                    "TTS_AUDIO" in up -> ModelNature.TTS_AUDIO
                    else -> ModelNature.TEXT_CHAT
                }
                val comp = when {
                    "TRIVIAL" in up -> "TRIVIAL"
                    "COMPLEX" in up -> "COMPLEX"
                    else -> "SIMPLE"
                }
                return OrchestratorDecision(nat, comp, null, needsWeb = (comp == "COMPLEX" && !hasMedia))
            }
        }
        return OrchestratorDecision(ModelNature.TEXT_CHAT, "SIMPLE", null, needsWeb = false)
    }

    internal fun fetchFreeWebContext(query: String): String = runCatching {
        val cleanQ = query.replace(Regex("\\s+"), " ").trim().take(120)
        val enc = URLEncoder.encode(cleanQ, "UTF-8")
        val ua = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
        val out = mutableListOf<String>()

        // 1. DuckDuckGo Lite (0 cle, fonctionne sur reseau mobile sans 429)
        runCatching {
            val html = webClient.newCall(
                Request.Builder().url("https://lite.duckduckgo.com/lite/?q=$enc").header("User-Agent", ua).build()
            ).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            if (html.isNotBlank()) {
                val doc = Jsoup.parse(html)
                val links = doc.select("a.result-link").map { it.text().trim() }
                val snips = doc.select("td.result-snippet").map { it.text().trim() }
                for (i in 0 until minOf(6, maxOf(links.size, snips.size))) {
                    val t = links.getOrNull(i).orEmpty()
                    val s = snips.getOrNull(i).orEmpty()
                    if (t.isNotBlank() || s.isNotBlank()) out += "• [Web] $t : $s"
                }
            }
        }

        // 2. Google News RSS (actualites recentes 2026)
        runCatching {
            val xml = webClient.newCall(
                Request.Builder().url("https://news.google.com/rss/search?q=$enc&hl=fr&gl=FR&ceid=FR:fr").header("User-Agent", ua).build()
            ).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            if (xml.isNotBlank()) {
                val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
                var inItem = false; var tag = ""; var title = ""; var pub = ""
                var ev = parser.eventType; var count = 0
                while (ev != XmlPullParser.END_DOCUMENT && count < 3) {
                    when (ev) {
                        XmlPullParser.START_TAG -> { tag = parser.name; if (tag == "item") { inItem = true; title = ""; pub = "" } }
                        XmlPullParser.TEXT -> if (inItem) when (tag) { "title" -> title += parser.text; "pubDate" -> pub += parser.text }
                        XmlPullParser.END_TAG -> if (parser.name == "item" && inItem) {
                            inItem = false
                            if (title.isNotBlank()) { out += "• [Actu ${pub.take(16)}] ${title.trim()}"; count++ }
                        }
                    }
                    ev = parser.next()
                }
            }
        }

        out.joinToString("\n").take(4000)
    }.getOrDefault("")

    private suspend fun runLocal(sys: String, prompt: String, keepConv: Boolean, media: List<MultimodalMedia>): Result<RouterResponse> {
        val localAtts = media.mapNotNull { m ->
            when {
                m.mimeType.startsWith("image/") -> LocalAttachment(m.file.absolutePath, AttachmentKind.IMAGE, m.displayName)
                m.mimeType.startsWith("audio/") -> LocalAttachment(m.file.absolutePath, AttachmentKind.AUDIO, m.displayName)
                else -> null
            }
        }
        return localGemma.generate(sys, prompt, keepConversation = keepConv, attachments = localAtts).map {
            val warn = if (it.thermalWarning) " [Surchauffe -> déchargé]" else ""
            RouterResponse(it.text, "gemma-4 [${it.backendUsed}]$warn")
        }
    }

    private fun buildGeminiPayload(
        spec: DiscoveredModel, sys: String, history: List<ChatMessageTurn>, prompt: String,
        encodedMedia: List<Triple<String, String, String>>, temp: Double, jsonOut: Boolean
    ): String = buildJsonObject {
        if (sys.isNotBlank() && spec.apiVersion != "v1") {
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
                    add(buildJsonObject { put("text", if (sys.isNotBlank() && spec.apiVersion == "v1") "Instructions : $sys\n\n$prompt" else prompt) })
                })
            })
        })
        val verNum = versionRegex.find(spec.id.lowercase())?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        put("generationConfig", buildJsonObject {
            if (verNum < 3.6) put("temperature", temp)
            put("maxOutputTokens", spec.outputLimit)
            if (jsonOut) put("responseMimeType", "application/json")
            if (spec.supportsThinking && verNum >= 2.5 && verNum < 3.0) {
                put("thinkingConfig", buildJsonObject { put("thinkingBudget", 0) })
            }
        })
    }.toString()

    private fun extractGeminiText(rawBody: String, jsonOutput: Boolean): String {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
        val text = root?.get("candidates")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject?.get("parts")?.jsonArray
            ?.mapNotNull { part ->
                val obj = part.jsonObject
                if (obj["thought"]?.jsonPrimitive?.booleanOrNull == true) null else obj["text"]?.jsonPrimitive?.contentOrNull
            }?.joinToString("")?.trim().orEmpty()
        return if (jsonOutput) text.removePrefix("```json").removePrefix("```").removeSuffix("```").trim() else text
    }

    private fun splitTextByBudget(text: String, maxCharsPerChunk: Int): List<String> {
        val chunks = mutableListOf<String>()
        var idx = 0
        while (idx < text.length) {
            val end = (idx + maxCharsPerChunk).coerceAtMost(text.length)
            if (end == text.length) {
                chunks += text.substring(idx)
                break
            }
            val splitAt = text.lastIndexOf('\n', end).takeIf { it > idx + maxCharsPerChunk / 2 } ?: end
            chunks += text.substring(idx, splitAt)
            idx = if (splitAt < end && text[splitAt] == '\n') splitAt + 1 else splitAt
        }
        return chunks.filter { it.isNotBlank() }
    }

    private fun parseRetryDelayMs(rawBody: String): Long? {
        val m = Regex("""retryDelay"\s*:\s*"(\d+)(?:\.\d+)?s""").find(rawBody) ?: return null
        val sec = m.groupValues[1].toLongOrNull() ?: return null
        return (sec * 1000L).coerceIn(2_000L, 120_000L)
    }

    fun keyHash8(apiKey: String): String = sha8(apiKey)
    private fun sha8(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(8)
}
