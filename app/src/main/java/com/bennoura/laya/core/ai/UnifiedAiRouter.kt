package com.bennoura.laya.core.ai

import android.util.Base64
import android.util.Xml
import com.bennoura.laya.core.db.AiModelStateEntity
import com.bennoura.laya.core.db.AiQuotaDao
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.LayaLogger
import com.bennoura.laya.core.storage.StorageGuard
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.StringReader
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    /** Argument propre extrait par la Passe 1 (décision sémantique) pour le skill dispatché. */
    val cleanArg: String? = null,
    val preSkillId: String? = null,
    val webContextUsed: String? = null,
    val generatedVideoPath: String? = null,
    val needsClarification: Boolean = false
)

/**
 * Décision sémantique de la Passe 1 — identique en Cloud (Gemini Decision)
 * et en Local (Gemma Decision). Aucun mot-clé, aucune regex d'intention :
 * l'intention, le skill et son argument sont compris par le sens de la
 * phrase, via le modèle décisionnel configuré.
 */
/**
 * Style visuel d'une image/vidéo à générer — décidé UNIQUEMENT par la
 * Passe 1 sémantique (champ `visualStyle` du JSON de décision), jamais
 * par des listes de mots en dur dans le code. La valeur vient du sens
 * de la demande ; `fromModelValue` ne fait qu'un appariement exact
 * (insensible à la casse) avec les noms de cet enum, avec repli
 * `UNSPECIFIED`. Les suffixes de prompt correspondants vivent dans
 * `defaults.json` / `laya_settings.json` (`imageStyleSuffixes`).
 */
enum class VisualStyle {
    PHOTOREALISTIC, ILLUSTRATION, CINEMATIC, MINIMAL, UNSPECIFIED;

    companion object {
        fun fromModelValue(raw: String?): VisualStyle =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: UNSPECIFIED
    }
}

data class SemanticDecision(val nature: ModelNature, val complexity: String, val skillId: String? = null, val cleanArg: String? = null, val imageCount: Int = 1, val needsMemory: Boolean = false, val shouldSaveMemory: Boolean = false, val needsWeb: Boolean = false, val preSkillId: String? = null, val needsClarification: Boolean = false, val visualStyle: VisualStyle = VisualStyle.UNSPECIFIED)
class UnifiedAiRouter(
    private val http: OkHttpClient,
    private val vault: SecretVault,
    private var quotaDao: AiQuotaDao,
    private val discovery: DynamicModelDiscovery,
    private val localGemma: LocalGemmaEngine,
    private val logger: LayaLogger? = null,
    /** Passe 1 sémantique locale (Gemma Decision) — null si indisponible. */
    private val localDecision: LocalGemmaDecision? = null,
    /** Lecture des prompts de routage externalisés (System/prompts/). */
    private val storageGuard: StorageGuard? = null
) {
    /**
     * Bascule Room (étape 4) : quand la base passe de la RAM au
     * disque, le routeur pointe son quotaDao vers la nouvelle base
     * sans être reconstruit — tous les appelants gardent la même
     * instance du routeur.
     */
    fun rebindQuotaDao(dao: AiQuotaDao) { quotaDao = dao }

    private val json = Json { ignoreUnknownKeys = true }
    private val pacificZone = ZoneId.of("America/Los_Angeles")
    private val versionRegex = Regex("""(\d+(?:\.\d+)?)""")
    @Volatile private var lastPollinationsCallMs = 0L
    private val polliMutex = Mutex()
    private val hfSpaceMutex = Mutex()
    private val hordeMutex = Mutex()
    private val agnesMutex = Mutex()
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
        onToken: ((String) -> Unit)? = null,
        routableTools: List<RoutableToolSpec> = emptyList(),
        enableOrchestrator: Boolean = false,
        routingHintQuery: String = prompt,
        hasAttachments: Boolean = media.isNotEmpty(),
        /** Passe 1 déjà calculée par l'appelant (évite une double décision). */
        decision: SemanticDecision? = null
    ): Result<RouterResponse> = withContext(Dispatchers.IO) {
        val globalMode = vault.getExecutionMode()
        val hintQ = routingHintQuery.ifBlank { prompt }

        // Pipeline sémantique en 2 passes (identique Cloud et Local) :
        // la Passe 1 (décision) est déjà faite par l'appelant si `decision`
        // est fourni, sinon elle est calculée ici. Aucune détection par
        // mot-clé/regex : l'intention vient du modèle décisionnel.
        val dec = if (decision != null) decision else if (enableOrchestrator && !jsonOutput && hintQ.isNotBlank() && mode == AiMode.FAST_ECONOMY) {
            runCatching { decide(hintQ, routableTools, hasAttachments) }.getOrNull()
        } else null

        if (mode == AiMode.OFFLINE_LOCAL || globalMode == ExecutionMode.LOCAL_ONLY) {
            onProgress?.invoke("Pipeline Local Gemma 4...")
            if (dec?.needsClarification == true) {
                return@withContext Result.success(RouterResponse("", "Gemma Decision", needsClarification = true))
            }
            if (dec?.skillId == "__CREATE_TOOL__" || dec?.skillId == "__MODIFY_TOOL__") {
                return@withContext Result.success(RouterResponse("", "Gemma Decision", skillDispatchId = dec.skillId, cleanArg = dec.cleanArg))
            }
            if (dec?.skillId == "__VIDEO_GEN__") {
                return@withContext Result.success(RouterResponse("", "Gemma Decision", skillDispatchId = "__VIDEO_GEN__", cleanArg = dec.cleanArg))
            }
            if (dec?.skillId != null) {
                return@withContext Result.success(RouterResponse("", "Gemma Decision", skillDispatchId = dec.skillId, cleanArg = dec.cleanArg))
            }
            if (dec?.preSkillId != null) {
                return@withContext Result.success(RouterResponse("", "Gemma Decision", preSkillId = dec.preSkillId, cleanArg = dec.cleanArg))
            }
            // Passe 2 locale : génération complète avec Gemma 4, sur le
            // moteur déjà chargé par la Passe 1 (pas de rechargement).
            return@withContext runLocal(systemInstruction, prompt, keepLocalConversation, media)
        }

        val apiKeys = vault.getGeminiApiKeys()
        val ptDay = pacificDay()
        quotaDao.purgeStaleDays(ptDay)

        if (apiKeys.isNotEmpty()) {
            onProgress?.invoke("Découverte 0-token & Markov...")
            discovery.discoverAllKeysParallel(apiKeys, forceRefresh = false)
        }

        var routedNature = ModelNature.TEXT_CHAT
        var effectivePreferQuality = (mode == AiMode.HIGH_QUALITY)

        // Passe 1 (Cloud) : la décision sémantique est la SEULE source de
        // l'intention (nature, skill, cleanArg, mémoire, web, clarification).
        val chosenOrchestrator = vault.getOrchestratorModelId()
        var preferHighRpd = false
        var decisionAllowsWeb: Boolean? = null
        if (dec != null && !jsonOutput && mode == AiMode.FAST_ECONOMY) {
            onProgress?.invoke("Décision sémantique (${dec.nature})...")
            if (dec.needsClarification) {
                return@withContext Result.success(RouterResponse("", chosenOrchestrator.ifBlank { "Gemini Decision" }, needsClarification = true))
            }
            if (dec.skillId == "__VIDEO_GEN__") {
                routedNature = ModelNature.VIDEO_GEN
            } else if (dec.skillId != null) {
                return@withContext Result.success(RouterResponse("", chosenOrchestrator.ifBlank { "Gemini Decision" }, skillDispatchId = dec.skillId, cleanArg = dec.cleanArg))
            } else if (dec.preSkillId != null) {
                return@withContext Result.success(RouterResponse("", chosenOrchestrator.ifBlank { "Gemini Decision" }, preSkillId = dec.preSkillId, cleanArg = dec.cleanArg))
            } else {
                routedNature = dec.nature
            }
            decisionAllowsWeb = dec.needsWeb
            when (dec.complexity) {
                "TRIVIAL" -> { preferHighRpd = true; decisionAllowsWeb = false }
                "COMPLEX" -> effectivePreferQuality = true
            }
        }

        // Séparation stricte : Vidéo = Agnès AI uniquement | Image = moteurs images uniquement.
        // Le sujet vient de la Passe 1 (cleanArg) : aucun nettoyage par
        // regex du prompt ici — la décision sémantique a déjà extrait
        // l'argument propre.
        if (routedNature == ModelNature.VIDEO_GEN) {
            val videoSubject = dec?.cleanArg?.takeIf { it.isNotBlank() } ?: prompt
            return@withContext generateVideoViaAgnes(videoSubject, vault.videosDir(), onProgress).map { f ->
                RouterResponse(
                    text = "Vidéo générée dans `Download/LayaOmni/Videos/${f.name}` *(via Agnès AI ${vault.getAgnesVideoModel()})*.",
                    modelUsed = "Agnes AI (${vault.getAgnesVideoModel()})",
                    generatedVideoPath = f.absolutePath
                )
            }
        }
        if (routedNature == ModelNature.IMAGE_GEN) {
            val imgRes = generateImageViaCloud(apiKeys, ptDay, prompt, onProgress, dec)
            if (imgRes != null) return@withContext imgRes
        }
        if (routedNature == ModelNature.TTS_AUDIO && apiKeys.isNotEmpty()) {
            val ttsSubject = dec?.cleanArg?.takeIf { it.isNotBlank() } ?: prompt
            val ttsRes = generateAudioViaCloud(apiKeys, ptDay, ttsSubject, onProgress)
            if (ttsRes != null) return@withContext ttsRes
        }

        // Le Web est décidé uniquement par la Passe 1 (dec.needsWeb,
        // compréhension sémantique) — aucune restriction arbitraire
        // sur la longueur de la demande, même un seul mot.
        val shouldRunWeb = useGoogleSearch && !jsonOutput && hintQ.isNotBlank() && when {
            decisionAllowsWeb != null -> decisionAllowsWeb
            hasAttachments -> false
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

        // 3. PRIORITÉ 1 : GEMINI (filtré par AiQuotaDao + MarkovPairStats)
        val encodedMedia = media.mapIndexedNotNull { idx, m ->
            if (m.file.exists() && m.file.length() <= 14_000_000L) {
                Triple("Image #${idx + 1} (${m.displayName}) :", m.mimeType, Base64.encodeToString(m.file.readBytes(), Base64.NO_WRAP))
            } else null
        }

        var lastErr = if (apiKeys.isEmpty()) "Aucune clé API Gemini" else "Aucun couple (clé, modèle) Gemini disponible."

        // Hors-ligne détecté : on coupe la boucle Cloud et on saute
        // aussi Groq/OpenRouter pour tomber direct sur Gemma 4 local.
        // Déclaré ici, à portée de `generate()` : le bloc Gemini
        // `if (apiKeys.isNotEmpty())` se referme avant les fallbacks.
        var offlineDetected = false

        if (apiKeys.isNotEmpty()) {
            val estInputTokens = (effectivePrompt.length + systemInstruction.length + history.sumOf { it.text.length }) / 3 + encodedMedia.size * 512
            val statesMap = quotaDao.getAllStates().associateBy { it.modelKey }
            val nowMs = System.currentTimeMillis()

            data class KeyModelCandidate(
                val keyIdx: Int, val apiKey: String, val keyHash: String, val spec: DiscoveredModel,
                val st: AiModelStateEntity, val hist: List<QuotaCallEntry>, val needWaitMs: Long, val rankScore: Double
            )

            val candidates = apiKeys.flatMapIndexed { kIdx, apiKey ->
                val kh = sha8(apiKey)
                discovery.discoverGeminiModels(apiKey, preferQuality = effectivePreferQuality, forceRefresh = false, keyHash = kh, preferHighRpd = preferHighRpd)
                    .mapNotNull { spec ->
                        if ((encodedMedia.isNotEmpty() || estInputTokens > 8_000) && "gemma" in spec.id.lowercase()) return@mapNotNull null
                        val stateKey = "$kh|${spec.id}"
                        val st = statesMap[stateKey]?.takeIf { it.pacificDay == ptDay } ?: AiModelStateEntity(stateKey, ptDay)
                        if (st.dailyBlocked || st.dailyCount >= spec.rpdLimit) return@mapNotNull null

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

            for (cand in candidates) {
                if (networkAttempts >= 64 || timeoutCount >= 8 || System.currentTimeMillis() > deadlineMs) break
                if (cand.spec.id in skip503ThisCall) continue
                if (cand.needWaitMs > 8_000L) continue
                if (cand.needWaitMs > 0L) delay(cand.needWaitMs)

                networkAttempts++
                val remRpd = (cand.spec.rpdLimit - cand.st.dailyCount).coerceAtLeast(0)
                val safeChunkChars = ((cand.spec.inputLimit * 0.72) * 2.5).toInt().coerceAtLeast(16_000)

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
                            val chunkEx = resPart.exceptionOrNull()
                            if (chunkEx is java.net.UnknownHostException || chunkEx is java.net.ConnectException) offlineDetected = true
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
                    // Hors-ligne détecté pendant le découpage : on ne
                    // passe pas au candidat suivant.
                    if (offlineDetected) break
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
                    if (ex is java.net.UnknownHostException || ex is java.net.ConnectException) {
                        // Perte totale de réseau/DNS : inutile de tester
                        // les autres clés — coupure immédiate de la
                        // boucle, bascule directe sur Gemma 4 local.
                        offlineDetected = true
                        break
                    }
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
                        if (code == 404) { skip503ThisCall += cand.spec.id; discovery.invalidateAllCaches() }
                        val retryMs = parseRetryDelayMs(rawBody) ?: if (code == 429) 60_000L else if (code == 503) 10_000L else 12_000L
                        val isDailyQuota = (code == 429 && (rawBody.contains("PerDay", true) || rawBody.contains("daily", true))) || code == 403 || code == 404
                        quotaDao.upsert(cand.st.copy(pacificDay = ptDay, dailyBlocked = isDailyQuota, cooldownUntilMs = if (isDailyQuota) 0L else System.currentTimeMillis() + retryMs))
                    }
                }
            }
        }

        // 4. FALLBACK 1 : GROQ (0-token /models + MarkovPairStats)
        // Sauté si le téléphone est hors-ligne : Gemma 4 local direct.
        if (!offlineDetected && encodedMedia.isEmpty()) {
            val groqKey = vault.getGroqKey()
            if (groqKey.isNotBlank()) {
                val groqBase = discovery.normalizeOpenAiBaseUrl(vault.getGroqBaseUrl())
                onProgress?.invoke("Fallback 1 : Groq (0-token discovery)...")
                callOpenAiCompatCascade(
                    providerTag = "groq", displayPrefix = "Groq", baseUrl = groqBase, apiKey = groqKey,
                    filterFreeOnly = false, systemInstruction = systemInstruction, history = history,
                    prompt = effectivePrompt, temperature = temperature, jsonOutput = jsonOutput,
                    webContextUsed = webCtxUsed, onProgress = onProgress
                )?.let { return@withContext it }
            }

            // 5. FALLBACK 2 : OPENROUTER (:free uniquement via 0-token /models + MarkovPairStats)
            val orKey = vault.getOpenRouterKey()
            if (orKey.isNotBlank()) {
                val orBase = discovery.normalizeOpenAiBaseUrl(vault.getOpenRouterBaseUrl())
                onProgress?.invoke("Fallback 2 : OpenRouter (:free)...")
                callOpenAiCompatCascade(
                    providerTag = "openrouter", displayPrefix = "OpenRouter", baseUrl = orBase, apiKey = orKey,
                    filterFreeOnly = true, systemInstruction = systemInstruction, history = history,
                    prompt = effectivePrompt, temperature = temperature, jsonOutput = jsonOutput,
                    webContextUsed = webCtxUsed, onProgress = onProgress,
                    extraHeaders = mapOf("HTTP-Referer" to "https://layaomni.local", "X-Title" to "LayaOmni")
                )?.let { return@withContext it }
            }
        }

        // 6. FALLBACK FINAL : GEMMA 4 LOCAL
        if (allowLocalFallback) {
            onProgress?.invoke("Fallback final : Gemma 4 Local...")
            return@withContext runLocal(systemInstruction, prompt, keepLocalConversation, media)
        }
        Result.failure(IllegalStateException("Échec Gemini + Groq + OpenRouter : $lastErr"))
    }

    private suspend fun callOpenAiCompatCascade(
        providerTag: String, displayPrefix: String, baseUrl: String, apiKey: String,
        filterFreeOnly: Boolean, systemInstruction: String, history: List<ChatMessageTurn>,
        prompt: String, temperature: Double, jsonOutput: Boolean, webContextUsed: String?,
        onProgress: ((String) -> Unit)?, extraHeaders: Map<String, String> = emptyMap()
    ): Result<RouterResponse>? {
        val models = discovery.discoverOpenAiCompatDiscovered(providerTag, baseUrl, apiKey, filterFreeOnly).take(8)
        if (models.isEmpty()) return null
        val endpoint = "${baseUrl.trimEnd('/')}/chat/completions"
        for (spec in models) {
            onProgress?.invoke("$displayPrefix : ${spec.id}...")
            val messages = buildJsonArray {
                if (systemInstruction.isNotBlank()) add(buildJsonObject { put("role", "system"); put("content", systemInstruction) })
                history.takeLast(12).forEach { turn ->
                    add(buildJsonObject { put("role", if (turn.role.equals("model", true)) "assistant" else "user"); put("content", turn.text) })
                }
                add(buildJsonObject { put("role", "user"); put("content", prompt) })
            }
            val payload = buildJsonObject {
                put("model", spec.id); put("messages", messages); put("temperature", temperature)
                put("max_tokens", spec.outputLimit.coerceIn(1024, 8192))
                if (jsonOutput) put("response_format", buildJsonObject { put("type", "json_object") })
            }.toString()
            val rqB = Request.Builder().url(endpoint).addHeader("Authorization", "Bearer ${apiKey.trim()}").post(payload.toRequestBody("application/json".toMediaType()))
            extraHeaders.forEach { (k, v) -> rqB.addHeader(k, v) }
            val t0 = System.currentTimeMillis()
            val out = runCatching { callClient.newCall(rqB.build()).execute().use { it.code to it.body?.string().orEmpty() } }
            val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            if (out.isFailure) { discovery.recordOutcome(providerTag, spec.id, false, lat, 408); continue }
            val (code, rawBody) = out.getOrThrow()
            if (code == 200) {
                val txt = runCatching {
                    json.parseToJsonElement(rawBody).jsonObject["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                }.getOrDefault("")
                val clean = if (jsonOutput) txt.removePrefix("```json").removePrefix("```").removeSuffix("```").trim() else txt
                if (clean.isNotBlank()) {
                    discovery.recordOutcome(providerTag, spec.id, true, lat, 200)
                    return Result.success(RouterResponse(clean, "$displayPrefix (${spec.id})", webContextUsed = webContextUsed))
                }
            }
            logger?.info("OpenAiRouter", "$displayPrefix HTTP $code (${spec.id}) : ${rawBody.take(120)}")
            discovery.recordOutcome(providerTag, spec.id, false, lat, code)
        }
        return null
    }

    /**
     * Agnès AI : unique moteur de génération vidéo (jamais utilisé pour les images).
     */
    suspend fun generateVideoViaAgnes(
        promptText: String,
        outDir: File = vault.videosDir(),
        onProgress: ((String) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        val agKey = vault.getAgnesKey().takeIf { it.isNotBlank() }
            ?: return@withContext Result.failure(IllegalStateException("Clé Agnès AI absente (Download/LayaOmni/Keys/Agnes.txt ou AGNES_KEY)."))
        val baseHost = vault.getAgnesBaseUrl().trim().trimEnd('/')
        val createUrl = if (baseHost.endsWith("/videos")) baseHost else "$baseHost/v1/videos"
        val model = vault.getAgnesVideoModel()
        // CONFORMITÉ STRICTE (2026-12-09) : le sujet vidéo arrive déjà
        // propre depuis la Passe 1 (cleanArg). Aucun retrait par regex
        // (« génère/crée/fais une vidéo... ») : le prompt est utilisé tel
        // quel, après simple rognage.
        val cleanPrompt = promptText.trim().ifBlank { promptText }

        agnesMutex.withLock {
            onProgress?.invoke("Création tâche vidéo Agnès ($model)...")
            runCatching {
                val payload = buildJsonObject {
                    put("model", model); put("mode", "text"); put("size", "720P")
                    put("aspect_ratio", "9:16"); put("seconds", "5"); put("n", 1)
                    put("prompt", cleanPrompt)
                }.toString()
                val rq = Request.Builder().url(createUrl).header("Authorization", "Bearer $agKey")
                    .post(payload.toRequestBody("application/json".toMediaType())).build()
                var raw = ""
                for (tryIdx in 1..6) {
                    val (cCode, cBody) = callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() }
                    if (cCode in 200..299) { raw = cBody; break }
                    logger?.info("AgnesVideo", "HTTP $cCode (try $tryIdx/6) sur $createUrl : ${cBody.take(240)}")
                    if (cCode in setOf(429, 502, 503, 504) && tryIdx < 6) {
                        onProgress?.invoke("File GPU Agnès ($cCode, tentative $tryIdx/6)...")
                        delay(5_000L * tryIdx)
                        continue
                    }
                    error("Agnès HTTP $cCode: ${cBody.take(160)}")
                }
                val root = json.parseToJsonElement(raw).jsonObject
                var vUrl = Regex("""https://[^"'\s]+\.(?:mp4|webm|mov)[^"'\s]*""").find(raw)?.value
                    ?: root["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") }
                if (vUrl.isNullOrBlank()) {
                    val vidId = root["video_id"]?.jsonPrimitive?.contentOrNull
                        ?: root["id"]?.jsonPrimitive?.contentOrNull
                        ?: error("video_id absent: ${raw.take(140)}")
                    val pollBase = baseHost.removeSuffix("/v1/videos").removeSuffix("/v1")
                    val pollUrl = "$pollBase/agnesapi?video_id=${URLEncoder.encode(vidId, "UTF-8")}&model_name=${URLEncoder.encode(model, "UTF-8")}"
                    for (attempt in 1..45) {
                        delay(3_000L)
                        onProgress?.invoke("Rendu vidéo Agnès (${attempt * 3}s)...")
                        val stRaw = webClient.newCall(Request.Builder().url(pollUrl).header("Authorization", "Bearer $agKey").build())
                            .execute().use { if (!it.isSuccessful) "" else it.body?.string().orEmpty() }
                        if (stRaw.isBlank()) continue
                        val stObj = runCatching { json.parseToJsonElement(stRaw).jsonObject }.getOrNull() ?: continue
                        val status = stObj["status"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                        if (status == "failed" || status == "error") error("Agnès génération échouée: ${stRaw.take(120)}")
                        val candUrl = stObj["url"]?.jsonPrimitive?.contentOrNull
                            ?: stObj["video_url"]?.jsonPrimitive?.contentOrNull
                            ?: Regex("""https://[^"'\s]+\.(?:mp4|webm|mov)[^"'\s]*""").find(stRaw)?.value
                        if (status == "completed" && !candUrl.isNullOrBlank()) { vUrl = candUrl; break }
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
    }

    /**
     * Passe 1 — Décision sémantique (identique Cloud et Local).
     * Cloud : orchestrateur / modèle décisionnel configuré (Gemini
     * Decision ou modèle choisi). Local (LOCAL_ONLY ou sans clé Gemini) :
     * Gemma Decision (Gemma 4 local, prompt externalisé). Aucun mot-clé,
     * aucune regex d'intention : tout est compris par le sens.
     */
    suspend fun decide(
        query: String,
        routableTools: List<RoutableToolSpec> = emptyList(),
        hasMedia: Boolean = false,
        allowClarification: Boolean = true
    ): SemanticDecision {
        val globalMode = vault.getExecutionMode()
        val apiKeys = vault.getGeminiApiKeys()
        val useLocal = globalMode == ExecutionMode.LOCAL_ONLY || apiKeys.isEmpty()
        val dec = if (useLocal) {
            localDecision?.decide(query, hasMedia)
                ?: SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE")
        } else {
            // Orchestrateur non configuré : ne jamais retomber en
            // TEXT_CHAT par défaut — premier modèle de décision sain,
            // sinon premier modèle TEXT_CHAT rapide découvert sur les clés.
            val chosenOrchestrator = vault.getOrchestratorModelId().ifBlank {
                apiKeys.firstNotNullOfOrNull { key ->
                    val kh = sha8(key)
                    val all = discovery.discoverAllModels(key)
                    all.firstOrNull { it.nature == ModelNature.DECISION && discovery.getPairHealth(kh, it.id) != false }?.id
                        ?: all.firstOrNull { it.nature == ModelNature.TEXT_CHAT && discovery.getPairHealth(kh, it.id) != false }?.id
                        ?: all.firstOrNull { it.nature == ModelNature.TEXT_CHAT }?.id
                }.orEmpty()
            }
            if (chosenOrchestrator.isBlank()) SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE")
            else runCatching {
                classifyWithChosenOrchestrator(apiKeys, chosenOrchestrator, query, hasMedia = hasMedia, routableTools = routableTools)
            }.getOrDefault(SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE"))
        }
        return if (!allowClarification && dec.needsClarification) dec.copy(needsClarification = false) else dec
    }

    /**
     * Synthèse vocale Gemini TTS : passe par AiQuotaDao (anti-429), calibre le découpage sur spec.outputLimit
     * et concatène proprement tous les blocs WAV PCM sans jamais couper avant la fin.
     */
    private suspend fun generateAudioViaCloud(
        apiKeys: List<String>, ptDay: String, prompt: String, onProgress: ((String) -> Unit)?
    ): Result<RouterResponse>? {
        val statesMap = quotaDao.getAllStates().associateBy { it.modelKey }
        val nowMs = System.currentTimeMillis()
        val candidates = apiKeys.flatMapIndexed { kIdx, apiKey ->
            val kh = sha8(apiKey)
            discovery.discoverByNature(apiKey, ModelNature.TTS_AUDIO, keyHash = kh).mapNotNull { spec ->
                val st = statesMap["$kh|${spec.id}"]?.takeIf { it.pacificDay == ptDay } ?: AiModelStateEntity("$kh|${spec.id}", ptDay)
                if (st.dailyBlocked || st.dailyCount >= spec.rpdLimit || st.cooldownUntilMs > nowMs) null
                else Triple(kIdx, apiKey, spec)
            }
        }.sortedByDescending { (_, key, spec) -> spec.dynamicScore + (if (discovery.getPairHealth(sha8(key), spec.id) == true) 500.0 else 0.0) }

        if (candidates.isEmpty()) return null
        // CONFORMITÉ STRICTE (2026-12-09) : le script TTS arrive déjà
        // propre depuis la Passe 1 (cleanArg). Aucun retrait par regex.
        val fullScript = prompt.trim()

        for ((kIdx, apiKey, spec) in candidates) {
            val kh = sha8(apiKey)
            val maxChars = (spec.outputLimit * 0.63).toInt().coerceIn(3200, 5200)
            val chunks = mutableListOf<String>()
            var rem = fullScript
            while (rem.length > maxChars) {
                val cut = rem.lastIndexOf('.', maxChars).takeIf { it > maxChars / 2 }
                    ?: rem.lastIndexOf(' ', maxChars).takeIf { it > maxChars / 2 }
                    ?: maxChars
                chunks += rem.substring(0, cut + 1).trim()
                rem = rem.substring(cut + 1).trim()
            }
            if (rem.isNotBlank()) chunks += rem

            val wavChunks = mutableListOf<ByteArray>()
            var hitQuota = false
            for ((cIdx, chunkText) in chunks.withIndex()) {
                onProgress?.invoke("Synthèse audio ${cIdx + 1}/${chunks.size} (${spec.id} [Clé #${kIdx + 1}])...")
                val pl = buildJsonObject {
                    put("contents", buildJsonArray {
                        add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", chunkText) }) }) })
                    })
                    put("generationConfig", buildJsonObject {
                        put("responseModalities", buildJsonArray { add(JsonPrimitive("AUDIO")) })
                        put("speechConfig", buildJsonObject {
                            put("voiceConfig", buildJsonObject {
                                put("prebuiltVoiceConfig", buildJsonObject { put("voiceName", vault.getTtsVoiceName()) })
                            })
                        })
                    })
                }.toString()
                val rq = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent")
                    .addHeader("x-goog-api-key", apiKey)
                    .post(pl.toRequestBody("application/json".toMediaType())).build()
                val res = runCatching { callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() } }
                if (res.isFailure) { hitQuota = true; break }
                val (code, rawBody) = res.getOrThrow()
                if (code == 200) {
                    val b64 = runCatching {
                        json.parseToJsonElement(rawBody).jsonObject["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                            ?.get("content")?.jsonObject?.get("parts")?.jsonArray?.firstOrNull()?.jsonObject
                            ?.get("inlineData")?.jsonObject?.get("data")?.jsonPrimitive?.contentOrNull
                    }.getOrNull()
                    if (!b64.isNullOrBlank()) {
                        wavChunks += Base64.decode(b64, Base64.DEFAULT)
                        val cur = quotaDao.getState("$kh|${spec.id}") ?: AiModelStateEntity("$kh|${spec.id}", ptDay)
                        quotaDao.upsert(cur.copy(pacificDay = ptDay, dailyCount = cur.dailyCount + 1, cooldownUntilMs = 0L))
                    } else { hitQuota = true; break }
                } else {
                    discovery.recordOutcome(kh, spec.id, false, 1000L, code)
                    val cur = quotaDao.getState("$kh|${spec.id}") ?: AiModelStateEntity("$kh|${spec.id}", ptDay)
                    val retryMs = parseRetryDelayMs(rawBody) ?: if (code == 429) 60_000L else 15_000L
                    quotaDao.upsert(cur.copy(pacificDay = ptDay, cooldownUntilMs = System.currentTimeMillis() + retryMs))
                    hitQuota = true; break
                }
            }
            if (!hitQuota && wavChunks.isNotEmpty()) {
                val outFile = File(vault.audioDir(), "tts_${System.currentTimeMillis() / 1000}.wav")
                if (wavChunks.size == 1) outFile.writeBytes(wavChunks.first())
                else outFile.writeBytes(mergeWavChunks(wavChunks))
                discovery.setPairHealth(kh, spec.id, true)
                return Result.success(
                    RouterResponse(
                        text = "Audio généré (${chunks.size} bloc(s)) dans `Download/LayaOmni/Audio/${outFile.name}` via **${spec.id}**.",
                        modelUsed = "${spec.id} [Clé #${kIdx + 1}]",
                        generatedAudioPath = outFile.absolutePath
                    )
                )
            }
        }
        return null
    }

    private fun mergeWavChunks(chunks: List<ByteArray>): ByteArray {
        val header = chunks.first().take(44).toByteArray()
        val pcmOut = ByteArrayOutputStream()
        chunks.forEach { b -> if (b.size > 44) pcmOut.write(b, 44, b.size - 44) }
        val pcmBytes = pcmOut.toByteArray()
        if (header.size == 44) {
            ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(4, 36 + pcmBytes.size)
                putInt(40, pcmBytes.size)
            }
        }
        return header + pcmBytes
    }

    /**
     * Génération d'images : vérifie AiQuotaDao (anti-429), n'utilise JAMAIS Agnès AI.
     * Le sujet (`decision.cleanArg`) et le style (`decision.visualStyle`)
     * viennent de la Passe 1 sémantique : aucune liste de mots en dur
     * ne lit plus la demande pour choisir un style.
     */
    private suspend fun generateImageViaCloud(
        apiKeys: List<String>, ptDay: String, prompt: String, onProgress: ((String) -> Unit)?,
        decision: SemanticDecision? = null
    ): Result<RouterResponse>? {
        val subject = decision?.cleanArg?.takeIf { it.isNotBlank() } ?: prompt.trim()
        val visualStyle = decision?.visualStyle ?: VisualStyle.UNSPECIFIED

        onProgress?.invoke("Optimisation du prompt visuel...")
        // Le sujet est déjà propre (Passe 1). La traduction vers
        // l'anglais est confiée au modèle texte (aucune détection de
        // langue par liste de mots) ; en échec, le sujet est utilisé tel quel.
        val refinedPrompt = if (apiKeys.isEmpty()) subject
        else (refineVisualPromptViaGoogleText(apiKeys, ptDay, subject) ?: subject)

        val errors = mutableListOf<String>()

        // Étape 1 — moteurs externes configurés, dans l'ordre choisi
        // par l'utilisateur (CF / Fal / Segmind / HF API + autres
        // moteurs HF) ; Pollinations et AI Horde passent en dernier.
        val externalOrder = vault.getImageEnginesOrder().filter { eng ->
            eng != "POLLI_SANA" && eng != "AI_HORDE" && when (eng) {
                "CF_FLUX" -> vault.getCfApiToken().isNotBlank()
                "FAL_FLUX" -> vault.getFalKey().isNotBlank()
                "SEGMIND_FLUX" -> vault.getSegmindKey().isNotBlank()
                "HF_API_FLUX" -> vault.getHfTokens().isNotEmpty()
                else -> true
            }
        }
        for (prov in externalOrder) {
            val genRes = dispatchSingleImageEngine(prov, refinedPrompt, visualStyle, onProgress)
            if (genRes.isSuccess) {
                val (label, file) = genRes.getOrThrow()
                return Result.success(RouterResponse("Image générée dans `Download/LayaOmni/Images/${file.name}` *(via $label)*.", label, file.absolutePath))
            }
            val errMsg = "$prov(${genRes.exceptionOrNull()?.message})"; errors += errMsg; logger?.info("ImageRouter", errMsg)
        }

        // Étape 2 — modèles Google Image (IMAGE_GEN), en cas d'absence
        // ou d'échec des moteurs externes.
        if (apiKeys.isNotEmpty()) {
            val statesMap = quotaDao.getAllStates().associateBy { it.modelKey }
            val nowMs = System.currentTimeMillis()
            val perKey = apiKeys.mapIndexed { kIdx, key ->
                val kh = sha8(key)
                Triple(kIdx, key, discovery.discoverByNature(key, ModelNature.IMAGE_GEN, keyHash = kh))
            }
            val maxM = perKey.maxOfOrNull { it.third.size } ?: 0
            for (mIdx in 0 until maxM) {
                for ((kIdx, apiKey, list) in perKey) {
                    if (mIdx >= list.size) continue
                    val spec = list[mIdx]
                    val kh = sha8(apiKey)
                    val st = statesMap["$kh|${spec.id}"]?.takeIf { it.pacificDay == ptDay } ?: AiModelStateEntity("$kh|${spec.id}", ptDay)
                    if (st.dailyBlocked || st.dailyCount >= spec.rpdLimit || st.cooldownUntilMs > nowMs) continue

                    onProgress?.invoke("Image Google (${spec.id} [Clé #${kIdx + 1}])...")
                    val pl = buildJsonObject {
                        put("contents", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", subject) }) }) }) })
                        put("generationConfig", buildJsonObject { put("responseModalities", buildJsonArray { add(JsonPrimitive("IMAGE")); add(JsonPrimitive("TEXT")) }) })
                    }.toString()
                    val rq = Request.Builder().url("https://generativelanguage.googleapis.com/${spec.apiVersion}/models/${spec.id}:generateContent")
                        .addHeader("x-goog-api-key", apiKey).post(pl.toRequestBody("application/json".toMediaType())).build()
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
                            quotaDao.upsert(st.copy(pacificDay = ptDay, dailyCount = st.dailyCount + 1, cooldownUntilMs = 0L))
                            return Result.success(RouterResponse(textSb.toString().trim().ifBlank { "Image générée dans Download/LayaOmni/Images/${File(savedPath).name}" }, "${spec.id} [Clé #${kIdx + 1}]", generatedImagePath = savedPath))
                        }
                    } else {
                        discovery.recordOutcome(kh, spec.id, false, 1000L, code)
                        val retryMs = parseRetryDelayMs(rawBody) ?: if (code == 429) 600_000L else 15_000L
                        quotaDao.upsert(st.copy(pacificDay = ptDay, cooldownUntilMs = System.currentTimeMillis() + retryMs))
                    }
                }
            }
        }

        // Étape 3 — Pollinations puis AI Horde, derniers recours.
        for (prov in listOf("POLLI_SANA", "AI_HORDE")) {
            val genRes = dispatchSingleImageEngine(prov, refinedPrompt, visualStyle, onProgress)
            if (genRes.isSuccess) {
                val (label, file) = genRes.getOrThrow()
                return Result.success(RouterResponse("Image générée dans `Download/LayaOmni/Images/${file.name}` *(via $label)*.", label, file.absolutePath))
            }
            val errMsg = "$prov(${genRes.exceptionOrNull()?.message})"; errors += errMsg; logger?.info("ImageRouter", errMsg)
        }
        return Result.failure(IllegalStateException("Échec générateurs images : ${errors.joinToString(" | ")}"))
    }

    private suspend fun dispatchSingleImageEngine(prov: String, prompt: String, style: VisualStyle, onProgress: ((String) -> Unit)?): Result<Pair<String, File>> {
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
                val pmList = discoverPollinationsModels(); val pm = pmList.firstOrNull { "flux" in it.lowercase() } ?: pmList.first()
                val w = (lastPollinationsCallMs + 5_500L - System.currentTimeMillis()).coerceAtLeast(0L)
                if (w > 0L) delay(w); lastPollinationsCallMs = System.currentTimeMillis()
                onProgress?.invoke("Pollinations ($pm)...")
                val url = "https://gen." + "pollinations.ai/image/${URLEncoder.encode(prompt.take(350), "UTF-8")}?model=$pm&width=768&height=768&seed=${sd % 999999}&nologo=true"
                runCatching {
                    callClient.newCall(Request.Builder().url(url).header("User-Agent", "LayaOmni/1.0").apply { vault.getPollinationsKey().takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") } }.build()).execute().use { r ->
                        if (!r.isSuccessful) error("HTTP ${r.code}")
                        val b = r.body?.bytes() ?: error("Vide"); if (b.size < 1500) error("Petit")
                        "Pollinations $pm" to File(vault.imagesDir(), "img_${System.currentTimeMillis()}_$pm.jpg").apply { writeBytes(b) }
                    }
                }
            }
            else -> hordeMutex.withLock { onProgress?.invoke("AI Horde HD..."); generateViaAiHorde(prompt, style).map { "AI Horde HD" to it } }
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
        val apiHost = "generativelanguage" + ".googleapis.com"
        for (key in apiKeys) {
            val textModel = discovery.discoverGeminiModels(key, preferQuality = false, keyHash = sha8(key)).firstOrNull() ?: continue
            val pl = buildJsonObject { put("contents", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", "${storageGuard?.readVisualTranslatePrompt()?.trim().orEmpty()} $userPrompt") }) }) }) }); put("generationConfig", buildJsonObject { put("maxOutputTokens", textModel.outputLimit) }) }.toString()
            val rq = Request.Builder().url("https://$apiHost/${textModel.apiVersion}/models/${textModel.id}:generateContent").addHeader("x-goog-api-key", key).post(pl.toRequestBody("application/json".toMediaType())).build()
            val txt = runCatching { webClient.newCall(rq).execute().use { r -> if (!r.isSuccessful) null else extractGeminiText(r.body?.string().orEmpty(), false) } }.getOrNull()?.takeIf { it.isNotBlank() }
            if (txt != null) return txt
        }
        return null
    }

    private suspend fun generateViaAiHorde(promptText: String, style: VisualStyle = VisualStyle.UNSPECIFIED): Result<File> = runCatching {
        // Le suffixe de style vient de la configuration externalisée
        // (`imageStyleSuffixes`) : aucun fragment anglais en dur ici.
        val suffix = vault.getImageStyleSuffix(style.name).takeIf { it.isNotBlank() }
        val styledPrompt = if (suffix != null) "${promptText}, $suffix" else promptText
        val reqBody = buildJsonObject {
            put("prompt", styledPrompt)
            if (style == VisualStyle.PHOTOREALISTIC) put("models", buildJsonArray { add(JsonPrimitive("AlbedoBase XL (SDXL)")); add(JsonPrimitive("Deliberate")) })
            put("params", buildJsonObject { put("width", 512); put("height", 512); put("steps", 18) })
        }.toString()
        val submitReq = Request.Builder().url("https://aihorde.net/api/v2/generate/async").addHeader("apikey", vault.getHordeKey())
            .addHeader("Client-Agent", "LayaOmni:3.3:android").post(reqBody.toRequestBody("application/json".toMediaType())).build()
        val idJson = callClient.newCall(submitReq).execute().use { if (!it.isSuccessful) error("Horde HTTP ${it.code}"); it.body?.string().orEmpty() }
        val jobId = json.parseToJsonElement(idJson).jsonObject["id"]?.jsonPrimitive?.contentOrNull ?: error("Horde ID absent")
        for (i in 1..20) {
            delay(2_000L)
            val chk = webClient.newCall(Request.Builder().url("https://aihorde.net/api/v2/generate/check/$jobId").build()).execute().use { it.body?.string().orEmpty() }
            if (runCatching { json.parseToJsonElement(chk).jsonObject["done"]?.jsonPrimitive?.booleanOrNull == true }.getOrDefault(false)) break
        }
        val stRaw = callClient.newCall(Request.Builder().url("https://aihorde.net/api/v2/generate/status/$jobId").build()).execute().use { it.body?.string().orEmpty() }
        val imgUrl = json.parseToJsonElement(stRaw).jsonObject["generations"]?.jsonArray?.firstOrNull()?.jsonObject?.get("img")?.jsonPrimitive?.contentOrNull ?: error("Aucune image AI Horde")
        val bytes = callClient.newCall(Request.Builder().url(imgUrl).build()).execute().use { it.body?.bytes() ?: error("Téléchargement vide") }
        File(vault.imagesDir(), "img_${System.currentTimeMillis() / 1000}.webp").apply { writeBytes(bytes) }
    }

    /**
     * Passe 1 Cloud — modèle décisionnel configuré (Gemini Decision ou
     * modèle choisi). L'API de décision structurée pose les questions
     * (les critères sont des descriptions en langage naturel lues par le
     * modèle, pas des mots-clés du code) ; sinon un appel JSON unique
     * avec le prompt externalisé (`router_cloud_decision.md`).
     * Renvoie aussi `needsMemory` et `cleanArg` (extrait par un second
     * appel léger quand l'API structurée a choisi un skill).
     */
    private suspend fun classifyWithChosenOrchestrator(apiKeys: List<String>, chosenModelId: String, prompt: String, hasMedia: Boolean, routableTools: List<RoutableToolSpec> = emptyList()): SemanticDecision {
        val fastClient = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
        for (key in apiKeys) {
            val kh = sha8(key)
            val all = discovery.discoverAllModels(key)
            val routerSpec = all.firstOrNull { it.id.equals(chosenModelId, ignoreCase = true) }
            if (routerSpec == null || discovery.getPairHealth(kh, routerSpec.id) == false) {
                // Modèle choisi introuvable ou en mauvaise santé sur cette
                // clé : on ne saute pas la décision — bascule immédiate
                // sur le JSON de décision avec le meilleur TEXT_CHAT.
                val jsonSpec = bestTextChatSpec(all, kh) ?: continue
                classifyViaJsonDecision(key, jsonSpec, all, prompt, hasMedia, routableTools)?.let { return it }
                continue
            }

            if (routerSpec.nature == ModelNature.DECISION || "createDecision" in routerSpec.supportedMethods) {
                val schemaObj = storageGuard?.readDecisionSchemaJson()?.takeIf { it.isNotBlank() }?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
                val questionsObj = schemaObj?.get("questions")?.jsonObject
                if (questionsObj == null) { val js = bestTextChatSpec(all, kh) ?: continue; classifyViaJsonDecision(key, js, all, prompt, hasMedia, routableTools)?.let { return it }; continue }
                val confTh = schemaObj["confidenceThreshold"]?.jsonPrimitive?.doubleOrNull ?: 0.62
                val saveMemTh = schemaObj["saveMemoryThreshold"]?.jsonPrimitive?.doubleOrNull ?: 0.78
                val webTh = schemaObj["webThreshold"]?.jsonPrimitive?.doubleOrNull ?: 0.65
                val filesTh = schemaObj["filesThreshold"]?.jsonPrimitive?.doubleOrNull ?: 0.65
                val memTh = schemaObj["memoryRecallThreshold"]?.jsonPrimitive?.doubleOrNull ?: 0.60
                val pl = buildJsonObject { put("model", routerSpec.id); put("input", prompt.take((routerSpec.inputLimit * 2).coerceAtLeast(1024))); put("questions", questionsObj) }.toString()
                val rq = Request.Builder().url(discovery.decisionUrlFor(routerSpec.apiVersion)).addHeader("x-goog-api-key", key).post(pl.toRequestBody("application/json".toMediaType())).build()
                val t0 = System.currentTimeMillis()
                val parsed = runCatching { fastClient.newCall(rq).execute().use { r -> val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L); if (!r.isSuccessful) { discovery.recordOutcome(kh, routerSpec.id, false, lat, r.code); null } else { discovery.recordOutcome(kh, routerSpec.id, true, lat, 200); json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["answers"]?.jsonObject } } }.getOrNull()
                if (parsed != null) {
                    val natObj = parsed["nature"]?.jsonObject; val natStr = natObj?.get("choice")?.jsonPrimitive?.contentOrNull.orEmpty(); val natConf = natObj?.get("confidence")?.jsonPrimitive?.doubleOrNull ?: 1.0
                    val compScore = parsed["complexity"]?.jsonObject?.get("score")?.jsonPrimitive?.doubleOrNull ?: 1.0
                    val comp = when { compScore < 0.6 -> "TRIVIAL"; compScore >= 1.5 -> "COMPLEX"; else -> "SIMPLE" }
                    val needsMemory = (parsed["needs_memory"]?.jsonObject?.get("noul")?.jsonPrimitive?.doubleOrNull ?: 0.0) >= memTh
                    val shouldSave = (parsed["should_save_memory"]?.jsonObject?.get("noul")?.jsonPrimitive?.doubleOrNull ?: 0.0) >= saveMemTh
                    val webProb = parsed["needs_web"]?.jsonObject?.get("noul")?.jsonPrimitive?.doubleOrNull ?: 0.0
                    val fileProb = parsed["needs_files"]?.jsonObject?.get("noul")?.jsonPrimitive?.doubleOrNull ?: 0.0
                    val vStyle = VisualStyle.fromModelValue(parsed["visual_style"]?.jsonObject?.get("choice")?.jsonPrimitive?.contentOrNull)
                    if (natStr == "CLARIFY_NEEDED" || natConf < confTh) return SemanticDecision(ModelNature.TEXT_CHAT, comp, needsClarification = true, needsMemory = needsMemory, shouldSaveMemory = shouldSave, visualStyle = vStyle)
                    if (natStr == "USE_SKILL") { if (hasMedia) return SemanticDecision(ModelNature.TEXT_CHAT, comp, null, prompt, 1, needsMemory, shouldSave, false, null, visualStyle = vStyle); val sel = runCatching { selectSkillViaJson(key, all, prompt, routableTools) }.getOrNull(); if (sel != null) return SemanticDecision(ModelNature.TEXT_CHAT, comp, sel.first, sel.second ?: prompt, sel.third, needsMemory, shouldSave, false, null, visualStyle = vStyle); val js = bestTextChatSpec(all, kh) ?: continue; classifyViaJsonDecision(key, js, all, prompt, hasMedia, routableTools)?.let { return it }; continue }
                    val nat = when (natStr) { "IMAGE_GEN" -> ModelNature.IMAGE_GEN; "VIDEO_GEN" -> ModelNature.VIDEO_GEN; "TTS_AUDIO" -> ModelNature.TTS_AUDIO; "CREATE_TOOL" -> return SemanticDecision(ModelNature.TEXT_CHAT, comp, skillId = "__CREATE_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSave); "MODIFY_TOOL" -> return SemanticDecision(ModelNature.TEXT_CHAT, comp, skillId = "__MODIFY_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSave); else -> ModelNature.TEXT_CHAT }
                    var cleanArg: String? = null; var imgCnt = 1
                    if (nat in setOf(ModelNature.IMAGE_GEN, ModelNature.VIDEO_GEN, ModelNature.TTS_AUDIO)) { val ex = runCatching { extractMediaParamsViaJson(key, all, prompt) }.getOrNull(); cleanArg = ex?.first ?: prompt; imgCnt = ex?.second ?: 1 }
                    if (nat == ModelNature.VIDEO_GEN) return SemanticDecision(ModelNature.VIDEO_GEN, comp, skillId = "__VIDEO_GEN__", cleanArg = cleanArg, needsMemory = needsMemory, shouldSaveMemory = shouldSave, visualStyle = vStyle)
                    val preSkill = if (!hasMedia && fileProb >= filesTh) "laya_files" else null; if (preSkill != null) cleanArg = prompt
                    val needsWeb = (webProb >= webTh) && !hasMedia && comp != "TRIVIAL" && preSkill == null
                    return SemanticDecision(nat, comp, null, cleanArg, imgCnt, needsMemory, shouldSave, needsWeb, preSkill, visualStyle = vStyle)
                }
                val js = bestTextChatSpec(all, kh) ?: continue; classifyViaJsonDecision(key, js, all, prompt, hasMedia, routableTools)?.let { return it }; continue
            }
            classifyViaJsonDecision(key, routerSpec, all, prompt, hasMedia, routableTools)?.let { return it }
        }
        return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", null, needsWeb = false)
    }

    /** Meilleur modèle TEXT_CHAT sur une clé : sain d'abord, sinon le premier. */
    private fun bestTextChatSpec(all: List<DiscoveredModel>, keyHash: String): DiscoveredModel? {
        val geminiText = all.filter { it.nature == ModelNature.TEXT_CHAT && "gemma" !in it.id.lowercase() }
            .sortedWith(compareByDescending<DiscoveredModel> { discovery.getPairHealth(keyHash, it.id) == true }
                .thenByDescending { "flash" in it.id.lowercase() }
                .thenByDescending { "lite" in it.id.lowercase() })
        return geminiText.firstOrNull { discovery.getPairHealth(keyHash, it.id) != false }
            ?: geminiText.firstOrNull()
            ?: all.firstOrNull { it.nature == ModelNature.TEXT_CHAT }
    }

    /**
     * Décision Cloud par un seul appel JSON (prompt externalisé
     * `router_cloud_decision.md`). Renvoie null si l'appel ou le
     * parsing échoue — l'appelant essaie alors la clé suivante.
     */
    private suspend fun classifyViaJsonDecision(
        key: String, spec: DiscoveredModel, all: List<DiscoveredModel>,
        prompt: String, hasMedia: Boolean, routableTools: List<RoutableToolSpec>
    ): SemanticDecision? {
        val fastClient = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
        // Un modèle DECISION ne supporte pas :generateContent : le
        // fallback JSON n'utilise JAMAIS un tel modèle — meilleur
        // TEXT_CHAT sain découvert sur la clé, sinon abandon (la clé
        // suivante sera essayée par l'appelant).
        val safeSpec = if (spec.nature == ModelNature.DECISION) {
            bestTextChatSpec(all, sha8(key)) ?: return null
        } else spec
            val allByNature = all.groupBy { it.nature }
            val table = buildString { allByNature.forEach { (nat, list) -> append("- ${nat.name} : ${list.map { it.id }.take(3).joinToString(", ")}\n") } }
            val skillsBlock = if (!hasMedia && routableTools.isNotEmpty()) {
                "\nCompétences disponibles :\n" + routableTools.joinToString("\n") { "- ${it.id} : ${it.name} — ${it.description.take(120)}" } + "\n"
            } else ""
            val decisionPrompt = storageGuard?.readRouterCloudDecisionPrompt()?.takeIf { it.isNotBlank() } ?: return null
            val pl = buildJsonObject {
                put("contents", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", "$decisionPrompt\n$table$skillsBlock\nDemande : ${prompt.take((safeSpec.inputLimit * 2).coerceAtLeast(1024))}\nJSON :") }) }) }) })
                // §9.8 : JSON garanti par le MIME type + 512 tokens — avec
                // 128 tokens, le modèle épuisait son budget avant le `{`
                // et la décision retombait sur TEXT_CHAT.
                put("generationConfig", buildJsonObject { put("responseMimeType", "application/json"); put("maxOutputTokens", safeSpec.outputLimit) })
            }.toString()
            val rq = Request.Builder().url("https://generativelanguage.googleapis.com/${safeSpec.apiVersion}/models/${safeSpec.id}:generateContent")
                .addHeader("x-goog-api-key", key).post(pl.toRequestBody("application/json".toMediaType())).build()
            val raw = runCatching {
                fastClient.newCall(rq).execute().use { resp ->
                    if (!resp.isSuccessful) null else json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray?.lastOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                }
            }.getOrNull().orEmpty()
            // Traçabilité Passe 1 : la décision brute est toujours
            // consignée (System/laya_debug.log) pour le diagnostic.
            if (raw.isNotBlank()) logger?.info("CloudRouter", "Passe 1 JSON (${safeSpec.id}) : ${raw.take(500)}")

            if (raw.isNotBlank()) {
                val s = raw.indexOf('{')
                val e = raw.lastIndexOf('}')
                val obj = if (s >= 0 && e > s) runCatching { json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject }.getOrNull() else null
                if (obj != null) {
                    val intent = obj["intent"]?.jsonPrimitive?.contentOrNull?.uppercase().orEmpty()
                    val skillId = obj["skillId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && !hasMedia }
                    val cleanArg = obj["cleanArg"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    val visualStyle = VisualStyle.fromModelValue(obj["visualStyle"]?.jsonPrimitive?.contentOrNull)
                    val imageCount = obj["imageCount"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 20) ?: 1

                    val needsMemory = obj["needsMemory"]?.jsonPrimitive?.booleanOrNull == true
                    val shouldSaveMemory = obj["shouldSaveMemory"]?.jsonPrimitive?.booleanOrNull == true
                    val needsWeb = obj["needsWeb"]?.jsonPrimitive?.booleanOrNull == true
                    val needsFiles = obj["needsFiles"]?.jsonPrimitive?.booleanOrNull == true
                    val comp = obj["complexity"]?.jsonPrimitive?.contentOrNull?.let { if (it in setOf("TRIVIAL", "COMPLEX")) it else "SIMPLE" } ?: "SIMPLE"
                    if (intent == "CLARIFY_NEEDED") return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", needsClarification = true, needsMemory = needsMemory, visualStyle = visualStyle)
                    if (intent == "VIDEO_GEN") return SemanticDecision(ModelNature.VIDEO_GEN, "SIMPLE", skillId = "__VIDEO_GEN__", needsMemory = needsMemory, visualStyle = visualStyle)
                    if (intent == "CREATE_TOOL") return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__CREATE_TOOL__", needsMemory = needsMemory)
                    if (intent == "MODIFY_TOOL") return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__MODIFY_TOOL__", needsMemory = needsMemory)
                    val nat = when (intent) {
                        "IMAGE_GEN" -> ModelNature.IMAGE_GEN
                        "TTS_AUDIO" -> ModelNature.TTS_AUDIO
                        else -> ModelNature.TEXT_CHAT
                    }
                    val preSkill = if (!hasMedia && skillId == null && needsFiles) "laya_files" else null
                    val web = needsWeb && !hasMedia && comp != "TRIVIAL" && preSkill == null && skillId == null
                    return SemanticDecision(nat, comp, skillId, cleanArg, imageCount, needsMemory, shouldSaveMemory, web, preSkill, visualStyle = visualStyle)
                }
            }
            if (raw.isBlank()) logger?.info("CloudRouter", "Passe 1 JSON (${safeSpec.id}) : réponse vide")
            else logger?.info("CloudRouter", "Passe 1 JSON (${safeSpec.id}) : JSON illisible (${raw.take(200)})")
        return null
    }


    /**
     * Sélection du skill (+ `cleanArg`, `imageCount`) par un appel JSON
     * léger — second temps de la Passe 1 structurée quand
     * `createDecision` a choisi USE_SKILL. Tourne sur le meilleur
     * modèle TEXT_CHAT de la clé (un modèle DECISION ne fait pas de
     * `:generateContent`), avec `responseMimeType = "application/json"`.
     * Prompt externalisé (`router_cloud_extract.md`). Renvoie null si
     * aucun skill de la liste ne correspond — l'appelant bascule
     * alors sur le JSON de décision.
     */
    private suspend fun selectSkillViaJson(
        apiKey: String,
        all: List<DiscoveredModel>,
        prompt: String,
        routableTools: List<RoutableToolSpec>
    ): Triple<String, String?, Int>? {
        if (routableTools.isEmpty()) return null
        val textSpec = bestTextChatSpec(all, sha8(apiKey)) ?: return null
        val selectPrompt = storageGuard?.readRouterCloudExtractPrompt()?.takeIf { it.isNotBlank() } ?: return null
        val fastClient = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
        val skillsBlock = routableTools.joinToString("\n") { "- ${it.id} : ${it.name} — ${it.description.take(120)}" }
        val pl = buildJsonObject {
            put("contents", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", "$selectPrompt\n\nCompétences disponibles :\n$skillsBlock\n\nDemande : ${prompt.take((textSpec.inputLimit * 2).coerceAtLeast(1024))}\nJSON :") }) }) }) })
            put("generationConfig", buildJsonObject { put("responseMimeType", "application/json"); put("maxOutputTokens", textSpec.outputLimit) })
        }.toString()
        val rq = Request.Builder().url("https://generativelanguage.googleapis.com/${textSpec.apiVersion}/models/${textSpec.id}:generateContent")
            .addHeader("x-goog-api-key", apiKey).post(pl.toRequestBody("application/json".toMediaType())).build()
        val raw = runCatching {
            fastClient.newCall(rq).execute().use { resp ->
                if (!resp.isSuccessful) null else json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray?.lastOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            }
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return null
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        val obj = runCatching { json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject }.getOrNull() ?: return null
        val skillId = obj["skillId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        if (routableTools.none { it.id == skillId }) return null
        val cleanArg = obj["cleanArg"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val imageCount = obj["imageCount"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 20) ?: 1
        return Triple(skillId, cleanArg, imageCount)
    }

    private suspend fun extractMediaParamsViaJson(apiKey: String, all: List<DiscoveredModel>, prompt: String): Pair<String, Int>? { val textSpec = bestTextChatSpec(all, sha8(apiKey)) ?: return null; val ep = storageGuard?.readRouterCloudExtractPrompt()?.takeIf { it.isNotBlank() } ?: return null; val fc = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build(); val apiHost = "generativelanguage" + ".googleapis.com"; val pl = buildJsonObject { put("contents", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", "$ep\n\nDemande : ${prompt.take((textSpec.inputLimit * 2).coerceAtLeast(1024))}\nJSON :") }) }) }) }); put("generationConfig", buildJsonObject { put("responseMimeType", "application/json"); put("maxOutputTokens", textSpec.outputLimit) }) }.toString(); val rq = Request.Builder().url("https://$apiHost/${textSpec.apiVersion}/models/${textSpec.id}:generateContent").addHeader("x-goog-api-key", apiKey).post(pl.toRequestBody("application/json".toMediaType())).build(); val raw = runCatching { fc.newCall(rq).execute().use { r -> if (!r.isSuccessful) null else extractGeminiText(r.body?.string().orEmpty(), false) } }.getOrNull().orEmpty(); val s = raw.indexOf('{'); val e = raw.lastIndexOf('}'); if (s < 0 || e <= s) return null; val o = runCatching { json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject }.getOrNull() ?: return null; return (o["cleanArg"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: prompt) to (o["imageCount"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 20) ?: 1) }

    internal fun fetchFreeWebContext(query: String): String = runCatching {
        val cleanQ = query.replace(Regex("\\s+"), " ").trim().take(120)
        val enc = URLEncoder.encode(cleanQ, "UTF-8")
        val ua = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
        val out = mutableListOf<String>()
        runCatching {
            val html = webClient.newCall(Request.Builder().url("https://lite.duckduckgo.com/lite/?q=$enc").header("User-Agent", ua).build()).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            if (html.isNotBlank()) {
                val doc = Jsoup.parse(html)
                val links = doc.select("a.result-link").map { it.text().trim() }
                val snips = doc.select("td.result-snippet").map { it.text().trim() }
                for (i in 0 until minOf(6, maxOf(links.size, snips.size))) {
                    val t = links.getOrNull(i).orEmpty(); val s = snips.getOrNull(i).orEmpty()
                    if (t.isNotBlank() || s.isNotBlank()) out += "• [Web] $t : $s"
                }
            }
        }
        runCatching {
            val xml = webClient.newCall(Request.Builder().url("https://news.google.com/rss/search?q=$enc&hl=fr&gl=FR&ceid=FR:fr").header("User-Agent", ua).build()).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
            if (xml.isNotBlank()) {
                val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
                var inItem = false; var tag = ""; var title = ""; var pub = ""
                var ev = parser.eventType; var count = 0
                while (ev != XmlPullParser.END_DOCUMENT && count < 3) {
                    when (ev) {
                        XmlPullParser.START_TAG -> { tag = parser.name; if (tag == "item") { inItem = true; title = ""; pub = "" } }
                        XmlPullParser.TEXT -> if (inItem) when (tag) { "title" -> title += parser.text; "pubDate" -> pub += parser.text }
                        XmlPullParser.END_TAG -> if (parser.name == "item" && inItem) {
                            inItem = false; if (title.isNotBlank()) { out += "• [Actu ${pub.take(16)}] ${title.trim()}"; count++ }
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
                add(buildJsonObject { put("role", turn.role); put("parts", buildJsonArray { add(buildJsonObject { put("text", turn.text) }) }) })
            }
            add(buildJsonObject {
                put("role", "user")
                put("parts", buildJsonArray {
                    encodedMedia.forEach { (label, mime, b64) ->
                        add(buildJsonObject { put("text", label) })
                        add(buildJsonObject { put("inlineData", buildJsonObject { put("mimeType", mime); put("data", b64) }) })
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
        val text = root?.get("candidates")?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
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
            if (end == text.length) { chunks += text.substring(idx); break }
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

    suspend fun embedText(text: String): FloatArray? = withContext(Dispatchers.IO) {
        val clean = text.trim(); if (clean.isBlank()) return@withContext null
        val keys = vault.getGeminiApiKeys(); if (keys.isEmpty()) return@withContext null
        val apiHost = "generativelanguage." + "googleapis.com"
        for (key in keys) {
            val embSpec = discovery.discoverAllModels(key, keyHash = sha8(key)).firstOrNull { it.nature == ModelNature.EMBEDDING || "embedContent" in it.supportedMethods } ?: continue
            val pl = buildJsonObject { put("model", "models/${embSpec.id}"); put("content", buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", clean.take((embSpec.inputLimit * 2).coerceAtLeast(512))) }) }) }) }.toString()
            val rq = Request.Builder().url("https://$apiHost/${embSpec.apiVersion}/models/${embSpec.id}:embedContent").addHeader("x-goog-api-key", key).post(pl.toRequestBody("application/json".toMediaType())).build()
            val vec = runCatching { http.newCall(rq).execute().use { r -> if (!r.isSuccessful) null else json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["embedding"]?.jsonObject?.get("values")?.jsonArray?.mapNotNull { it.jsonPrimitive.floatOrNull }?.toFloatArray() } }.getOrNull()
            if (vec != null && vec.isNotEmpty()) return@withContext vec
        }
        null
    }

    fun keyHash8(apiKey: String): String = sha8(apiKey)
    private fun sha8(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(8)
}
