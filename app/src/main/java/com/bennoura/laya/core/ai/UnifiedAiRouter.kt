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
import kotlin.random.Random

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

data class SemanticDecision(
    val nature: ModelNature,
    val complexity: String,
    val skillId: String? = null,
    /** Argument propre extrait de la phrase pour le skill (ex. « 42 * 18 »). */
    val cleanArg: String? = null,
    /** Nombre d'images demandées (IMAGE_GEN uniquement, 1 par défaut). */
    val imageCount: Int = 1,
    val needsMemory: Boolean = false,
    val needsWeb: Boolean = false,
    val preSkillId: String? = null,
    val needsClarification: Boolean = false,
    /** Style visuel décidé en Passe 1 (IMAGE_GEN / VIDEO_GEN uniquement). */
    val visualStyle: VisualStyle = VisualStyle.UNSPECIFIED,
    /** Fait durable à mémoriser (Passe 1) — consommé par la ViewModel. */
    val shouldSaveMemory: Boolean = false,
    /** Évite la réécriture du prompt visuel quand l'outil fournit déjà un prompt anglais détaillé. */
    val skipPromptRefine: Boolean = false
)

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

    /**
     * Client SSE : le flux `:streamGenerateContent` reste ouvert le temps
     * de la génération — pas de `callTimeout` global, lecture longue.
     */
    private val sseClient = http.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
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
        /** Streaming token par token (`:streamGenerateContent`, SSE). */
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
            // Modèles à écarter pour cet appel (404 = inexistant, timeout).
            val skipThisCall = mutableSetOf<String>()

            for (cand in candidates) {
                if (networkAttempts >= 64 || timeoutCount >= 8 || System.currentTimeMillis() > deadlineMs) break
                if (cand.spec.id in skipThisCall) continue
                if (cand.needWaitMs > 8_000L) continue
                if (cand.needWaitMs > 0L) delay(cand.needWaitMs)

                networkAttempts++
                val remRpd = (cand.spec.rpdLimit - cand.st.dailyCount).coerceAtLeast(0)
                val safeChunkChars = ((cand.spec.inputLimit * 0.72) * 2.5).toInt().coerceAtLeast(16_000)

                // URL de génération dérivée du document de découverte —
                // version ou méthode inconnue : candidat écarté.
                val genUrl = discovery.modelMethodUrl(cand.spec.apiVersion, "generateContent", cand.spec.id)
                if (genUrl.isBlank()) continue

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
                            .url(genUrl)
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
                            .url(genUrl)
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

                // Streaming SSE : si l'appelant écoute les tokens, on
                // tente d'abord `:streamGenerateContent?alt=sse` ; en
                // échec, repli sur l'appel non-streaming ci-dessous.
                if (onToken != null && !jsonOutput) {
                    val streamUrl = discovery.modelMethodUrl(cand.spec.apiVersion, "streamGenerateContent", cand.spec.id)
                        .takeIf { it.isNotBlank() }?.let { "$it?alt=sse" }
                    if (streamUrl != null) {
                        val tSse0 = System.currentTimeMillis()
                        val sseText = streamGeminiText(streamUrl, cand.apiKey, pl, onToken)
                        val sseLatMs = (System.currentTimeMillis() - tSse0).coerceAtLeast(1L)
                        if (sseText != null) {
                            discovery.recordOutcome(cand.keyHash, cand.spec.id, true, sseLatMs, 200)
                            val totalTok = estInputTokens + sseText.length / 3 + 512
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
                            return@withContext Result.success(RouterResponse(sseText, "${cand.spec.id}$keyTag", webContextUsed = webCtxUsed))
                        }
                        logger?.info("CloudRouter", "SSE indisponible (${cand.spec.id}) : repli non-streaming")
                    }
                }

                val rq = Request.Builder()
                    .url(genUrl)
                    .addHeader("x-goog-api-key", cand.apiKey)
                    .post(pl.toRequestBody("application/json".toMediaType())).build()

                val tCall0 = System.currentTimeMillis()
                val outcome = executeGeminiWith503Retry(rq)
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
                    if (ex is java.net.SocketTimeoutException || ex is java.io.InterruptedIOException) skipThisCall += cand.spec.id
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
                        if (code == 404) {
                            // Modèle inexistant : écarté pour cet appel,
                            // sans invalider les caches ni le bloquer
                            // pour la journée.
                            skipThisCall += cand.spec.id
                        } else {
                            // Quota APPRIS (QuotaFailure / RetryInfo) ou
                            // reprise par défaut (503 déjà réessayé 3×).
                            val learned = learnedQuotaState(cand.st, ptDay, code, rawBody)
                            if (learned != null) quotaDao.upsert(learned)
                            else {
                                val retryMs = parseRetryDelayMs(rawBody) ?: if (code == 503) 10_000L else 12_000L
                                quotaDao.upsert(cand.st.copy(cooldownUntilMs = System.currentTimeMillis() + retryMs))
                            }
                        }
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
        onProgress: ((String) -> Unit)? = null,
        referenceImage: File? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        val agKey = vault.getAgnesKey().takeIf { it.isNotBlank() }
            ?: return@withContext Result.failure(IllegalStateException("Clé Agnès AI absente (Download/LayaOmni/Keys/Agnes.txt ou AGNES_KEY)."))
        val baseHost = vault.getAgnesBaseUrl().trim().trimEnd('/')
        val createUrl = if (baseHost.endsWith("/videos")) baseHost else "$baseHost/v1/videos"
        val configuredModel = vault.getAgnesVideoModel().ifBlank { "agnes-video-v2.0" }
        val modelCandidates = listOf(configuredModel, "agnes-video-v2.0").distinct()
        val cleanPrompt = promptText.trim().ifBlank { promptText }.take(500)

        val refDataUri = referenceImage?.takeIf { it.exists() && it.length() in 1_000L..2_500_000L }?.let { f ->
            val mime = if (f.extension.equals("png", true)) "image/png" else if (f.extension.equals("webp", true)) "image/webp" else "image/jpeg"
            "data:$mime;base64,${Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)}"
        }

        agnesMutex.withLock {
            runCatching {
                var raw = ""
                var activeModel = configuredModel
                var lastErr = "Agnès vidéo indisponible"
                modelLoop@ for (candidateModel in modelCandidates) {
                    activeModel = candidateModel
                    onProgress?.invoke("Création tâche vidéo Agnès ($activeModel)...")
                    val isV2Free = "v2.0" in activeModel.lowercase()
                    val payload = buildJsonObject {
                        put("model", activeModel)
                        put("prompt", cleanPrompt)
                        if (isV2Free) {
                            put("num_frames", 97)
                            put("frame_rate", 12)
                            put("width", 480)
                            put("height", 854)
                            if (refDataUri != null) put("image", refDataUri)
                        } else {
                            put("seconds", "10")
                            put("mode", if (refDataUri != null) "keyframe" else "text")
                            put("size", "720P")
                            if (refDataUri == null) put("aspect_ratio", "9:16")
                            if (refDataUri != null) put("first_frame", refDataUri) else put("n", 1)
                        }
                    }.toString()
                    val rq = Request.Builder().url(createUrl).header("Authorization", "Bearer $agKey")
                        .post(payload.toRequestBody("application/json".toMediaType())).build()
                    for (tryIdx in 1..4) {
                        val (cCode, cBody) = callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() }
                        if (cCode in 200..299) {
                            raw = cBody
                            break@modelLoop
                        }
                        logger?.info("AgnesVideo", "HTTP $cCode ($activeModel, try $tryIdx/4) : ${cBody.take(240)}")
                        lastErr = "Agnès HTTP $cCode ($activeModel): ${cBody.take(140)}"
                        if (cCode in setOf(400, 401, 402, 403, 404, 422) && candidateModel != modelCandidates.last()) {
                            continue@modelLoop
                        }
                        if (cCode in setOf(429, 502, 503, 504) && tryIdx < 4) {
                            onProgress?.invoke("File GPU Agnès ($cCode, tentative $tryIdx/4)...")
                            delay(5_000L * tryIdx)
                            continue
                        }
                        break
                    }
                }
                if (raw.isBlank()) error(lastErr)

                val root = json.parseToJsonElement(raw).jsonObject
                var vUrl = Regex("""https://[^"'\s]+\.(?:mp4|webm|mov)[^"'\s]*""").find(raw)?.value
                    ?: root["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("http") }
                if (vUrl.isNullOrBlank()) {
                    val dataObj = runCatching { root["data"]?.jsonObject }.getOrNull()
                    val vidId = root["video_id"]?.jsonPrimitive?.contentOrNull
                        ?: root["id"]?.jsonPrimitive?.contentOrNull
                        ?: root["task_id"]?.jsonPrimitive?.contentOrNull
                        ?: dataObj?.get("video_id")?.jsonPrimitive?.contentOrNull
                        ?: dataObj?.get("id")?.jsonPrimitive?.contentOrNull
                        ?: error("video_id absent: ${raw.take(160)}")
                    val innerId = if (vidId.startsWith("video_")) {
                        runCatching {
                            val b64 = vidId.removePrefix("video_")
                            val padded = b64 + "=".repeat((4 - b64.length % 4) % 4)
                            val decoded = String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
                            Regex("""video_id:([^;]+)""").find(decoded)?.groupValues?.get(1)?.trim()
                        }.getOrNull()
                    } else null
                    val pollIds = listOfNotNull(vidId, innerId?.takeIf { it != vidId })
                    val pollBase = baseHost.removeSuffix("/v1/videos").removeSuffix("/v1")
                    for (attempt in 1..60) {
                        delay(5_000L)
                        onProgress?.invoke("Rendu vidéo Agnès $activeModel (${attempt * 5}s)...")
                        for (pid in pollIds) {
                            val pollUrl = "$pollBase/agnesapi?video_id=${URLEncoder.encode(pid, "UTF-8")}&model_name=${URLEncoder.encode(activeModel, "UTF-8")}"
                            val stRaw = webClient.newCall(Request.Builder().url(pollUrl).header("Authorization", "Bearer $agKey").build())
                                .execute().use { if (!it.isSuccessful) "" else it.body?.string().orEmpty() }
                            if (stRaw.isBlank()) continue
                            val stObj = runCatching { json.parseToJsonElement(stRaw).jsonObject }.getOrNull() ?: continue
                            val status = (stObj["status"]?.jsonPrimitive?.contentOrNull
                                ?: stObj["state"]?.jsonPrimitive?.contentOrNull).orEmpty().lowercase()
                            if (status in setOf("failed", "error", "cancelled", "canceled", "rejected")) {
                                error("Agnès génération échouée: ${stRaw.take(160)}")
                            }
                            val metaObj = runCatching { stObj["metadata"]?.jsonObject }.getOrNull()
                            val outObj = runCatching { stObj["output"]?.jsonObject }.getOrNull()
                            val dObj = runCatching { stObj["data"]?.jsonObject }.getOrNull()
                            val candUrl = metaObj?.get("url")?.jsonPrimitive?.contentOrNull
                                ?: metaObj?.get("video_url")?.jsonPrimitive?.contentOrNull
                                ?: outObj?.get("url")?.jsonPrimitive?.contentOrNull
                                ?: outObj?.get("video_url")?.jsonPrimitive?.contentOrNull
                                ?: dObj?.get("url")?.jsonPrimitive?.contentOrNull
                                ?: dObj?.get("video_url")?.jsonPrimitive?.contentOrNull
                                ?: stObj["url"]?.jsonPrimitive?.contentOrNull
                                ?: stObj["video_url"]?.jsonPrimitive?.contentOrNull
                                ?: Regex("""https://[^"'\s]+\.(?:mp4|webm|mov)[^"'\s]*""").find(stRaw)?.value
                            if (status in setOf("completed", "succeeded", "done", "success", "finished", "ready") && !candUrl.isNullOrBlank()) {
                                vUrl = candUrl
                                break
                            }
                        }
                        if (!vUrl.isNullOrBlank()) break
                    }
                }
                val finalUrl = vUrl ?: error("Timeout vidéo Agnès IA (>5 min)")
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
        allowClarification: Boolean = true,
        recentContext: String = ""
    ): SemanticDecision = withContext(Dispatchers.IO) {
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
                classifyWithChosenOrchestrator(apiKeys, chosenOrchestrator, query, hasMedia = hasMedia, routableTools = routableTools, recentContext = recentContext)
            }.getOrDefault(SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE"))
        }
        if (!allowClarification && dec.needsClarification) dec.copy(needsClarification = false) else dec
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
                val ttsUrl = discovery.modelMethodUrl(spec.apiVersion, "generateContent", spec.id)
                if (ttsUrl.isBlank()) continue
                val rq = Request.Builder()
                    .url(ttsUrl)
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
                    val learned = learnedQuotaState(cur, ptDay, code, rawBody)
                    if (learned != null) quotaDao.upsert(learned)
                    else {
                        val retryMs = parseRetryDelayMs(rawBody) ?: 15_000L
                        quotaDao.upsert(cur.copy(pacificDay = ptDay, cooldownUntilMs = System.currentTimeMillis() + retryMs))
                    }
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
        val refinedPrompt = if (apiKeys.isEmpty() || decision?.skipPromptRefine == true) subject
        else (refineVisualPromptViaGoogleText(apiKeys, ptDay, subject) ?: subject)

        val errors = mutableListOf<String>()

        // Étape 1 — moteurs externes configurés (inclut AGNES_IMAGE si clé Agnès présente)
        val rawOrder = vault.getImageEnginesOrder().let { ord ->
            if (vault.getAgnesKey().isNotBlank() && "AGNES_IMAGE" !in ord) ord + "AGNES_IMAGE" else ord
        }
        val externalOrder = rawOrder.filter { eng ->
            eng != "POLLI_SANA" && eng != "AI_HORDE" && when (eng) {
                "CF_FLUX" -> vault.getCfApiToken().isNotBlank()
                "FAL_FLUX" -> vault.getFalKey().isNotBlank()
                "SEGMIND_FLUX" -> vault.getSegmindKey().isNotBlank()
                "HF_API_FLUX" -> vault.getHfTokens().isNotEmpty()
                "AGNES_IMAGE" -> vault.getAgnesKey().isNotBlank()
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
                    val imgUrl = discovery.modelMethodUrl(spec.apiVersion, "generateContent", spec.id)
                    if (imgUrl.isBlank()) continue
                    val rq = Request.Builder().url(imgUrl)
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
                        val learned = learnedQuotaState(st, ptDay, code, rawBody)
                        if (learned != null) quotaDao.upsert(learned)
                        else {
                            val retryMs = parseRetryDelayMs(rawBody) ?: if (code == 429) 600_000L else 15_000L
                            quotaDao.upsert(st.copy(pacificDay = ptDay, cooldownUntilMs = System.currentTimeMillis() + retryMs))
                        }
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
            "AGNES_IMAGE" -> { onProgress?.invoke("Agnès Image 2.5..."); generateViaAgnesImage(tx).map { "Agnes Image 2.5" to it } }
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
                val enc = URLEncoder.encode(prompt.take(350), "UTF-8").replace("+", "%20")
                val polliKey = vault.getPollinationsKey().takeIf { it.isNotBlank() }
                val candidatesUrl = buildList {
                    if (polliKey != null) add("https://gen." + "pollinations.ai/image/$enc?model=$pm&width=768&height=768&seed=${sd % 999999}&nologo=true")
                    add("https://image." + "pollinations.ai/prompt/$enc?model=flux&width=768&height=768&seed=${sd % 999999}&nologo=true")
                    if (polliKey == null) add("https://gen." + "pollinations.ai/image/$enc?model=$pm&width=768&height=768&seed=${sd % 999999}&nologo=true")
                }
                runCatching {
                    var lastPolliErr = "HTTP 400"
                    var saved: File? = null
                    for (u in candidatesUrl) {
                        val res = runCatching {
                            callClient.newCall(Request.Builder().url(u).header("User-Agent", "LayaOmni/1.0").apply { if (polliKey != null && "gen." in u) header("Authorization", "Bearer $polliKey") }.build()).execute().use { r ->
                                if (!r.isSuccessful) error("HTTP ${r.code}")
                                val b = r.body?.bytes() ?: error("Vide"); if (b.size < 1500) error("Petit")
                                File(vault.imagesDir(), "img_${System.currentTimeMillis()}_$pm.jpg").apply { writeBytes(b) }
                            }
                        }
                        if (res.isSuccess) { saved = res.getOrThrow(); break }
                        lastPolliErr = res.exceptionOrNull()?.message ?: "échec"
                    }
                    val f = saved ?: error(lastPolliErr)
                    "Pollinations $pm" to f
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
        val u = Regex("""https://[^"'\s]+\.(?:webp|png|jpg|jpeg)""").find(sse)?.value ?: Regex(""""url"\s*:\s*"([^"]+)""").find(sse)?.groupValues?.get(1) ?: error("$tag url")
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
        val raw = callClient.newCall(Request.Builder().url(url).header("Authorization", "Bearer $tok").post(buildJsonObject { put("prompt", promptText); put("steps", 4) }.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { if (!it.isSuccessful) error("CF ${it.code}"); it.body?.string().orEmpty() }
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
        val tok = vault.getHfTokens().randomOrNull() ?: error("HF_TOKENS absent")
        val directUrl = "https://router.huggingface." + "co/hf-inference/models/black-forest-labs/FLUX.1-schnell"
        val directBytes = runCatching {
            callClient.newCall(Request.Builder().url(directUrl).header("Authorization", "Bearer $tok")
                .post(buildJsonObject { put("inputs", promptText) }.toString().toRequestBody("application/json".toMediaType())).build())
                .execute().use { if (!it.isSuccessful) error("HF Direct ${it.code}"); it.body?.bytes() ?: error("HF vide") }
        }.getOrNull()?.takeIf { it.size >= 1500 }
        if (directBytes != null) {
            return@runCatching File(vault.imagesDir(), "img_${System.currentTimeMillis()}_hfapi.jpg").apply { writeBytes(directBytes) }
        }
        val raw = callClient.newCall(Request.Builder().url("https://router.huggingface." + "co/nscale/v1/images/generations")
            .header("Authorization", "Bearer $tok")
            .post(buildJsonObject { put("model", "black-forest-labs/FLUX.1-schnell"); put("prompt", promptText); put("response_format", "b64_json") }.toString().toRequestBody("application/json".toMediaType())).build())
            .execute().use { if (!it.isSuccessful) error("HF API ${it.code}"); it.body?.string().orEmpty() }
        val b64 = json.parseToJsonElement(raw).jsonObject["data"]?.jsonArray?.firstOrNull()?.jsonObject?.get("b64_json")?.jsonPrimitive?.contentOrNull ?: error("HF b64 absent")
        val b = Base64.decode(b64, Base64.DEFAULT)
        if (b.size < 1500) error("HF petit")
        File(vault.imagesDir(), "img_${System.currentTimeMillis()}_hfapi.jpg").apply { writeBytes(b) }
    }

    private suspend fun generateViaAgnesImage(promptText: String): Result<File> = agnesMutex.withLock {
        runCatching {
            val agKey = vault.getAgnesKey().takeIf { it.isNotBlank() } ?: error("AGNES_KEY absent")
            val baseHost = vault.getAgnesBaseUrl().trim().trimEnd('/')
            val url = if (baseHost.endsWith("/v1")) "$baseHost/images/generations" else "$baseHost/v1/images/generations"
            val payload = buildJsonObject {
                put("model", "agnes-image-2.5-flash")
                put("prompt", promptText)
                put("n", 1)
                put("size", "1K")
                put("ratio", "1:1")
                put("extra_body", buildJsonObject { put("response_format", "url") })
            }.toString()
            val raw = callClient.newCall(
                Request.Builder().url(url).header("Authorization", "Bearer $agKey")
                    .post(payload.toRequestBody("application/json".toMediaType())).build()
            ).execute().use { if (!it.isSuccessful) error("AgnesImg ${it.code}"); it.body?.string().orEmpty() }
            val first = json.parseToJsonElement(raw).jsonObject["data"]?.jsonArray?.firstOrNull()?.jsonObject ?: error("AgnesImg data absent")
            val imgUrl = first["url"]?.jsonPrimitive?.contentOrNull
            val b64 = first["b64_json"]?.jsonPrimitive?.contentOrNull
            val bytes = when {
                !imgUrl.isNullOrBlank() -> callClient.newCall(Request.Builder().url(imgUrl).build()).execute().use {
                    if (!it.isSuccessful) error("AgnesImg dl ${it.code}"); it.body?.bytes() ?: error("AgnesImg vide")
                }
                !b64.isNullOrBlank() -> Base64.decode(b64, Base64.DEFAULT)
                else -> error("AgnesImg url/b64 absent")
            }
            if (bytes.size < 1500) error("AgnesImg petit")
            File(vault.imagesDir(), "img_${System.currentTimeMillis()}_agnes.jpg").apply { writeBytes(bytes) }
        }
    }

    private suspend fun refineVisualPromptViaGoogleText(apiKeys: List<String>, ptDay: String, userPrompt: String): String? {
        for (key in apiKeys) {
            val kh = sha8(key)
            val models = discovery.discoverGeminiModels(key, preferQuality = false, keyHash = kh).take(4)
            for (textModel in models) {
                val refineUrl = discovery.modelMethodUrl(textModel.apiVersion, "generateContent", textModel.id)
                if (refineUrl.isBlank()) continue
                val pl = buildJsonObject {
                    put("contents", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", "Translate this image description literally into English, keeping every detail of the subject, setting, colors and atmosphere (max 60 words, no quotes): $userPrompt") }) }) }) })
                    put("generationConfig", buildJsonObject {
                        put("maxOutputTokens", 512)
                        thinkingConfigElement(textModel)?.let { put("thinkingConfig", it) }
                    })
                }.toString()
                val rq = Request.Builder().url(refineUrl)
                    .addHeader("x-goog-api-key", key).post(pl.toRequestBody("application/json".toMediaType())).build()
                var code = 0
                val t0 = System.currentTimeMillis()
                val txt = runCatching {
                    webClient.newCall(rq).execute().use { resp ->
                        code = resp.code
                        if (!resp.isSuccessful) null else json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
                            ?.mapNotNull { part ->
                                val po = part.jsonObject
                                if (po["thought"]?.jsonPrimitive?.booleanOrNull == true) null else po["text"]?.jsonPrimitive?.contentOrNull
                            }?.joinToString("")?.trim()
                    }
                }.getOrNull()?.takeIf { it.isNotBlank() }
                val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                if (txt != null) {
                    discovery.recordOutcome(kh, textModel.id, true, lat, 200)
                    return txt
                }
                if (code != 0 && code != 200) discovery.recordOutcome(kh, textModel.id, false, lat, code)
            }
        }
        return null
    }

    private suspend fun generateViaAiHorde(promptText: String, style: VisualStyle = VisualStyle.UNSPECIFIED): Result<File> = runCatching {
        // Le suffixe de style vient de la configuration externalisée
        // (`imageStyleSuffixes`) : aucun fragment anglais en dur ici.
        val suffix = vault.getImageStyleSuffix(style.name).takeIf { it.isNotBlank() }
        val styledPrompt = if (suffix != null) "${promptText.take(360)}, $suffix" else promptText.take(400)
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
     * Extraction défensive d'une réponse `choice` de l'API Decisions.
     * La forme exacte renvoyée varie selon la version de l'API
     * (`v1alpha/decisions` ne renvoie pas toujours `{"choice": ...}`) :
     * (a) `choice` chaîne ; (b) `choices` tableau — premier élément,
     * chaîne directe ou objet `choice` / `value` / `text` ; (c)
     * `topChoice` chaîne ; (d) l'élément lui-même s'il est une
     * primitive chaîne. Aucune forme devinée au-delà de celles-ci :
     * "" si illisible (le journal brut permet de voir la forme réelle).
     * Le paramètre est un `JsonElement` (et non `JsonObject`) pour que
     * la forme (d) soit lisible sans que `.jsonObject` ne lève.
     */
    private fun extractChoiceAnswer(el: JsonElement?): String {
        if (el is JsonPrimitive) return el.contentOrNull.orEmpty()
        if (el !is JsonObject) return ""
        el["choice"]?.let { v -> if (v is JsonPrimitive) v.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it } }
        val choices = el["choices"]
        if (choices is JsonArray && choices.isNotEmpty()) {
            val first = choices[0]
            if (first is JsonPrimitive) first.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
            if (first is JsonObject) {
                for (k in listOf("choice", "value", "text")) {
                    first[k]?.let { v -> if (v is JsonPrimitive) v.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it } }
                }
            }
        }
        el["topChoice"]?.let { v -> if (v is JsonPrimitive) v.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it } }
        return ""
    }

    /**
     * Extraction défensive d'une réponse numérique (`noul` / `score`) :
     * essaie les clés données dans l'ordre (`noul` sinon `probability`
     * sinon `value` ; `score` sinon `value`), ou l'élément lui-même
     * s'il est un nombre. null si illisible.
     */
    private fun extractNumberAnswer(el: JsonElement?, vararg keys: String): Double? {
        if (el is JsonPrimitive) return el.doubleOrNull
        if (el !is JsonObject) return null
        for (k in keys) {
            el[k]?.let { v -> if (v is JsonPrimitive) v.doubleOrNull?.let { return it } }
        }
        return null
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
    private fun thinkingConfigElement(spec: DiscoveredModel): JsonObject? {
        if (!spec.supportsThinking) return null
        val verNum = versionRegex.find(spec.id.lowercase())?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        return when {
            verNum >= 2.5 && verNum < 3.0 -> buildJsonObject { put("thinkingBudget", 0) }
            verNum >= 3.0 -> {
                val lvl = if ("flash" in spec.id.lowercase()) "minimal" else "low"
                buildJsonObject { put("thinkingLevel", lvl) }
            }
            else -> null
        }
    }

    private suspend fun classifyWithChosenOrchestrator(apiKeys: List<String>, chosenModelId: String, prompt: String, hasMedia: Boolean, routableTools: List<RoutableToolSpec> = emptyList(), recentContext: String = ""): SemanticDecision {
        val fastClient = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
        val skipModelsThisCall = mutableSetOf<String>()
        for (key in apiKeys) {
            val kh = sha8(key)
            val all = discovery.discoverAllModels(key)
            val routerSpec = all.firstOrNull { it.id.equals(chosenModelId, ignoreCase = true) }
            if (routerSpec == null) {
                // Orchestrateur introuvable dans les modèles découverts :
                // le saut du chemin structuré est journalisé (sinon
                // invisible) avec ce que la découverte a réellement vu.
                val decisionKnown = all.filter { it.nature == ModelNature.DECISION }
                logger?.info("CloudRouter", "Passe 1 structurée sautée : orchestrateur \"$chosenModelId\" introuvable parmi ${all.size} modèles découverts ; DECISION connus=${decisionKnown.map { it.id }} (santé=${decisionKnown.map { discovery.getPairHealth(kh, it.id) }})")
                val jsonSpec = bestTextChatSpec(all, kh) ?: continue
                classifyViaJsonDecision(key, jsonSpec, all, prompt, hasMedia, routableTools, recentContext, skipModelsThisCall)?.let { return it }
                continue
            }
            if (discovery.getPairHealth(kh, routerSpec.id) == false) {
                // Orchestrateur connu mais en mauvaise santé sur cette
                // clé : bascule immédiate sur le JSON de décision.
                logger?.info("CloudRouter", "Passe 1 structurée sautée : orchestrateur \"${routerSpec.id}\" en mauvaise santé sur cette clé (santé=false)")
                val jsonSpec = bestTextChatSpec(all, kh) ?: continue
                classifyViaJsonDecision(key, jsonSpec, all, prompt, hasMedia, routableTools, recentContext, skipModelsThisCall)?.let { return it }
                continue
            }

            // Orchestrateur explicite de l'utilisateur : le modèle
            // configuré est traité comme DECISION même si ses méthodes
            // découvertes ne listent pas `createDecision`.
            val isConfiguredOrchestrator = vault.getOrchestratorModelId().isNotBlank() &&
                routerSpec.id.equals(vault.getOrchestratorModelId(), ignoreCase = true)
            if (routerSpec.nature == ModelNature.DECISION || "createDecision" in routerSpec.supportedMethods || isConfiguredOrchestrator) {
                // Schéma de décision externalisé : questions et seuils lus
                // depuis System/prompts/decision_schema.json — zéro
                // repli en dur. Schéma illisible ou incomplet → abandon
                // du chemin structuré, le repli JSON prend le relais.
                val schemaObj = storageGuard?.readDecisionSchemaJson()?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
                val questionsObj = schemaObj?.get("questions")?.jsonObject
                val confTh = schemaObj?.get("confidenceThreshold")?.jsonPrimitive?.doubleOrNull
                val saveMemTh = schemaObj?.get("saveMemoryThreshold")?.jsonPrimitive?.doubleOrNull
                val webTh = schemaObj?.get("webThreshold")?.jsonPrimitive?.doubleOrNull
                val filesTh = schemaObj?.get("filesThreshold")?.jsonPrimitive?.doubleOrNull
                val memTh = schemaObj?.get("memoryRecallThreshold")?.jsonPrimitive?.doubleOrNull
                if (questionsObj == null || confTh == null || saveMemTh == null || webTh == null || filesTh == null || memTh == null) {
                    // Schéma illisible ou incomplet : on nomme les champs
                    // manquants (sinon le saut reste inexplicable).
                    val missingFields = listOf(
                        "questions" to (questionsObj == null),
                        "confidenceThreshold" to (confTh == null),
                        "saveMemoryThreshold" to (saveMemTh == null),
                        "webThreshold" to (webTh == null),
                        "filesThreshold" to (filesTh == null),
                        "memoryRecallThreshold" to (memTh == null)
                    ).filter { it.second }.map { it.first }
                    logger?.info("CloudRouter", "Passe 1 structurée sautée : schéma decision_schema.json ${if (schemaObj == null) "illisible (parse null)" else "incomplet"} — champs manquants=$missingFields")
                    val jsonSpec = bestTextChatSpec(all, kh) ?: continue
                    classifyViaJsonDecision(key, jsonSpec, all, prompt, hasMedia, routableTools, recentContext, skipModelsThisCall)?.let { return it }
                    continue
                }
                // Sonde : version qui liste le modèle décisionnel ;
                // repli = version du modèle choisi (chemin config).
                val decisionVer = discovery.decisionVersion()
                val decisionUrl = discovery.decisionUrlFor(
                    decisionVer.ifBlank { routerSpec.apiVersion }
                )
                if (decisionUrl.isBlank()) {
                    logger?.info("CloudRouter", "Passe 1 structurée sautée : decisionUrl vide — decisionVersion()=\"$decisionVer\", apiVersion du modèle=\"${routerSpec.apiVersion}\"")
                    val jsonSpec = bestTextChatSpec(all, kh) ?: continue
                    classifyViaJsonDecision(key, jsonSpec, all, prompt, hasMedia, routableTools, recentContext, skipModelsThisCall)?.let { return it }
                    continue
                }
                // Questions lues depuis le schéma externalisé : le
                // `questions` du JSON est envoyé tel quel à l'API
                // (8 intentions, types choice/score/noul du schéma).
                val pl = buildJsonObject {
                    put("model", routerSpec.id)
                    put("input", prompt.take((routerSpec.inputLimit * 2).coerceAtLeast(1024)))
                    put("questions", questionsObj)
                }.toString()

                val rq = Request.Builder().url(decisionUrl).addHeader("x-goog-api-key", key)
                    .post(pl.toRequestBody("application/json".toMediaType())).build()
                // Réponse brute consignée (traçabilité du contrat
                // noul/score, comme le chemin JSON) avant parsing.
                // Comptabilité quota : la réponse décisions porte
                // `usage.total_output_tokens = 0` (réponses calibrées,
                // aucun texte généré) — l'appel ne consomme que des
                // tokens d'entrée ; rien n'est compté en sortie.
                val structuredAttempt = runCatching {
                    fastClient.newCall(rq).execute().use { resp ->
                        resp.code to (if (resp.isSuccessful) resp.body?.string().orEmpty() else "")
                    }
                }
                val (structuredCode, rawStructured) = structuredAttempt.getOrDefault(0 to "")
                structuredAttempt.onFailure { ex ->
                    // Exception avant toute réponse (timeout, réseau…) :
                    // code 0, aucune trace sinon — on journalise la
                    // classe et le message (jamais de clé API ici).
                    logger?.info("CloudRouter", "Passe 1 structurée (${routerSpec.id}) : appel POST en échec — ${ex::class.simpleName}: ${ex.message?.take(200).orEmpty()} (code 0, aucune réponse)")
                }
                if (structuredAttempt.exceptionOrNull()?.let { it is java.net.UnknownHostException || it is java.net.ConnectException } == true) {
                    return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", null, needsWeb = false)
                }
                if (rawStructured.isNotBlank()) {
                    logger?.info("CloudRouter", "Passe 1 structurée (${routerSpec.id}) : ${rawStructured.take(800)}")
                }
                if (structuredCode == 200 && rawStructured.isBlank()) {
                    logger?.info("CloudRouter", "Passe 1 structurée (${routerSpec.id}) : HTTP 200 mais corps vide")
                }
                if (structuredCode != 0 && structuredCode != 200) {
                    logger?.info("CloudRouter", "Passe 1 structurée (${routerSpec.id}) : HTTP $structuredCode sans corps exploitable")
                    discovery.recordOutcome(kh, routerSpec.id, false, httpCode = structuredCode)
                }
                val parsed = if (rawStructured.isBlank()) null else runCatching {
                    json.parseToJsonElement(rawStructured).jsonObject["answers"]?.jsonObject
                }.getOrNull()

                if (parsed != null) {
                    discovery.setPairHealth(kh, routerSpec.id, true)
                    // Réponses lues selon les types du schéma (contrat
                    // officiel) : choice → `choice`, score → `score`
                    // (espérance 0..2 sur 3 critères), noul → `noul`
                    // (P(true) ∈ [0,1]). Les seuils viennent du schéma.
                    val natEl = parsed["nature"]
                    val natStr = extractChoiceAnswer(natEl)
                    if (natStr.isBlank()) {
                        // Nature illisible : on journalise l'objet brut
                        // pour voir la forme réelle — jamais de repli
                        // deviné vers une intention.
                        logger?.info("CloudRouter", "Passe 1 structurée : nature illisible — answers[\"nature\"] = ${natEl.toString().take(500)}")
                    }
                    val natConf = extractNumberAnswer(natEl, "confidence") ?: 1.0
                    val compScore = extractNumberAnswer(parsed["complexity"], "score", "value") ?: 1.0
                    val comp = when { compScore < 0.6 -> "TRIVIAL"; compScore >= 1.5 -> "COMPLEX"; else -> "SIMPLE" }
                    val needsMemory = (extractNumberAnswer(parsed["needs_memory"], "noul", "probability", "value") ?: 0.0) >= memTh
                    val shouldSave = (extractNumberAnswer(parsed["should_save_memory"], "noul", "probability", "value") ?: 0.0) >= saveMemTh
                    val webProb = extractNumberAnswer(parsed["needs_web"], "noul", "probability", "value") ?: 0.0
                    val fileProb = extractNumberAnswer(parsed["needs_files"], "noul", "probability", "value") ?: 0.0
                    val visualStyle = VisualStyle.fromModelValue(
                        extractChoiceAnswer(parsed["visual_style"]).takeIf { it.isNotBlank() }
                    )
                    if (natStr == "CLARIFY_NEEDED" || natConf < confTh) return SemanticDecision(ModelNature.TEXT_CHAT, comp, needsClarification = true, needsMemory = needsMemory, shouldSaveMemory = shouldSave, visualStyle = visualStyle)
                    // USE_SKILL = second temps JSON léger — sélection du
                    // skill + cleanArg + imageCount sur le meilleur
                    // TEXT_CHAT (un modèle DECISION ne fait pas de
                    // :generateContent). Échec de sélection → bascule JSON.
                    if (natStr == "USE_SKILL") {
                        if (hasMedia) return SemanticDecision(ModelNature.TEXT_CHAT, comp, null, prompt, 1, needsMemory, shouldSaveMemory = shouldSave, needsWeb = false, visualStyle = visualStyle)
                        var selected = runCatching { selectSkillViaJson(key, all, prompt, routableTools, recentContext, skipModelsThisCall) }.getOrNull()
                        if (selected == null) {
                            for (altKey in apiKeys) {
                                if (altKey == key) continue
                                val altAll = discovery.discoverAllModels(altKey)
                                selected = runCatching { selectSkillViaJson(altKey, altAll, prompt, routableTools, recentContext, skipModelsThisCall) }.getOrNull()
                                if (selected != null) break
                            }
                        }
                        if (selected != null) {
                            return SemanticDecision(ModelNature.TEXT_CHAT, comp, selected.first, selected.second ?: prompt, selected.third, needsMemory, shouldSaveMemory = shouldSave, needsWeb = false, visualStyle = visualStyle)
                        }
                        if (fileProb >= filesTh && routableTools.any { it.id == "laya_files" }) {
                            val arg = if (recentContext.isNotBlank()) "Contexte récent :\n$recentContext\n\nDemande : $prompt" else prompt
                            return SemanticDecision(ModelNature.TEXT_CHAT, comp, "laya_files", arg, 1, needsMemory, shouldSaveMemory = shouldSave, needsWeb = false, visualStyle = visualStyle)
                        }
                        val jsonSpec = bestTextChatSpec(all, kh) ?: continue
                        classifyViaJsonDecision(key, jsonSpec, all, prompt, hasMedia, routableTools, recentContext, skipModelsThisCall)?.let { return it }
                        continue
                    }
                    val nat = when (natStr) {
                        "IMAGE_GEN" -> ModelNature.IMAGE_GEN
                        "VIDEO_GEN" -> return SemanticDecision(ModelNature.VIDEO_GEN, comp, skillId = "__VIDEO_GEN__", needsMemory = needsMemory, shouldSaveMemory = shouldSave, visualStyle = visualStyle)
                        "TTS_AUDIO" -> ModelNature.TTS_AUDIO
                        "CREATE_TOOL" -> return SemanticDecision(ModelNature.TEXT_CHAT, comp, skillId = "__CREATE_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSave)
                        "MODIFY_TOOL" -> return SemanticDecision(ModelNature.TEXT_CHAT, comp, skillId = "__MODIFY_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSave)
                        else -> ModelNature.TEXT_CHAT
                    }
                    val preSkill = if (!hasMedia && fileProb >= filesTh) "laya_files" else null
                    val needsWeb = (webProb >= webTh) && !hasMedia && comp != "TRIVIAL" && preSkill == null
                    // Sans skill, l'argument propre d'une génération
                    // média est la demande elle-même (zéro-regex :
                    // rien à retirer) — la Passe 1 la renvoie donc
                    // telle quelle pour IMAGE_GEN / TTS_AUDIO.
                    val cleanArg = if (preSkill != null || nat == ModelNature.IMAGE_GEN || nat == ModelNature.TTS_AUDIO) prompt else null
                    return SemanticDecision(nat, comp, null, cleanArg, 1, needsMemory, shouldSaveMemory = shouldSave, needsWeb = needsWeb, preSkillId = preSkill, visualStyle = visualStyle)
                }
                // Échec de l'API structurée (HTTP != 200 / timeout) :
                // bascule immédiate sur le JSON de décision, même clé.
                val jsonSpec = bestTextChatSpec(all, kh) ?: continue
                classifyViaJsonDecision(key, jsonSpec, all, prompt, hasMedia, routableTools, recentContext, skipModelsThisCall)?.let { return it }
                continue
            }

            // Modèle sans API de décision structurée : JSON direct.
            classifyViaJsonDecision(key, routerSpec, all, prompt, hasMedia, routableTools, recentContext, skipModelsThisCall)?.let { return it }
        }
        return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", null, needsWeb = false)
    }

    /** Nombre max de modèles TEXT_CHAT essayés par clé dans le repli JSON. */
    private val maxJsonFallbackCandidates = 5

    /**
     * Candidats TEXT_CHAT ordonnés pour le repli JSON : flash rapide
     * d'abord, puis pro, puis les autres, gemma en dernier — même ordre
     * de tier que le tri de DynamicModelDiscovery (flash/pro 90-120,
     * autres 40, gemma 20). Sains (santé != false) avant les autres.
     * Tri sur les métadonnées des modèles (nature, id, santé) uniquement
     * — jamais sur la demande utilisateur, aucun nom de modèle en dur,
     * aucun modèle DECISION (pas de :generateContent pour eux).
     */
    private fun bestTextChatCandidates(all: List<DiscoveredModel>, keyHash: String): List<DiscoveredModel> {
        val text = all.filter { it.nature == ModelNature.TEXT_CHAT }
        val healthById = text.associate { it.id to discovery.getPairHealth(keyHash, it.id) }
        // Tier dynamique sur l'id du modèle : flash < pro < autres < gemma.
        fun tier(id: String): Int {
            val low = id.lowercase()
            return when {
                "flash" in low -> 0
                "pro" in low -> 1
                "gemma" in low -> 3
                else -> 2
            }
        }
        val byTier = compareBy<DiscoveredModel>({ tier(it.id) }, { it.id })
        val healthy = text.filter { healthById[it.id] != false }.sortedWith(byTier)
        val unhealthy = text.filter { healthById[it.id] == false }.sortedWith(byTier)
        return (healthy + unhealthy).take(maxJsonFallbackCandidates)
    }

    /** Meilleur modèle TEXT_CHAT sur une clé : tête des candidats ordonnés. */
    private fun bestTextChatSpec(all: List<DiscoveredModel>, keyHash: String): DiscoveredModel? =
        bestTextChatCandidates(all, keyHash).firstOrNull()

    /**
     * Décision Cloud par appels JSON (prompt externalisé
     * `router_cloud_decision.md`). Essaie les candidats TEXT_CHAT
     * ordonnés (modèle demandé d'abord, puis flash, pro, autres,
     * gemma en dernier — sains d'abord) jusqu'à ce que l'un retourne
     * une décision ; un modèle DECISION ne fait jamais de
     * :generateContent. Renvoie null si tous échouent — l'appelant
     * essaie alors la clé suivante.
     */
    private suspend fun classifyViaJsonDecision(
        key: String, spec: DiscoveredModel, all: List<DiscoveredModel>,
        prompt: String, hasMedia: Boolean, routableTools: List<RoutableToolSpec>,
        recentContext: String = "",
        skipModelsThisCall: MutableSet<String> = mutableSetOf()
    ): SemanticDecision? {
        val fastClient = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
        val keyHash = sha8(key)
        val candidates = (if (spec.nature == ModelNature.TEXT_CHAT) {
            (listOf(spec) + bestTextChatCandidates(all, keyHash)).distinctBy { it.id }
        } else {
            bestTextChatCandidates(all, keyHash)
        }).filter { it.id !in skipModelsThisCall }
        if (candidates.isEmpty()) {
            logger?.info("CloudRouter", "Passe 1 JSON : aucun candidat TEXT_CHAT disponible (${all.size} modèles)")
            return null
        }
        val allByNature = all.groupBy { it.nature }
        val table = buildString { allByNature.forEach { (nat, list) -> append("- ${nat.name} : ${list.map { it.id }.take(3).joinToString(", ")}\n") } }
        val skillsBlock = if (!hasMedia && routableTools.isNotEmpty()) {
            "\nCompétences disponibles :\n" + routableTools.joinToString("\n") { "- ${it.id} : ${it.name} — ${it.description.take(120)}" } + "\n"
        } else ""
        val decisionPrompt = storageGuard?.readRouterCloudDecisionPrompt()?.takeIf { it.isNotBlank() } ?: run {
            logger?.info("CloudRouter", "Passe 1 JSON : prompt router_cloud_decision.md illisible/vide — repli abandonné")
            return null
        }
        val ctxBlock = if (recentContext.isNotBlank()) "\nContexte récent :\n${recentContext.take(600)}\n" else ""
        val promptText = "$decisionPrompt\n$table$skillsBlock$ctxBlock\nDemande : ${prompt.take(1500)}\nJSON :"
        val offlineFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        for (candidate in candidates) {
            val pl = buildJsonObject {
                put("contents", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", promptText) }) }) }) })
                put("generationConfig", buildJsonObject {
                    put("responseMimeType", "application/json")
                    put("maxOutputTokens", 2048)
                    thinkingConfigElement(candidate)?.let { put("thinkingConfig", it) }
                })
            }.toString()
            classifyViaJsonDecisionOnModel(fastClient, key, keyHash, candidate, pl, hasMedia, offlineFlag, skipModelsThisCall)?.let { return it }
            if (offlineFlag.get()) return null
        }
        return null
    }

    private suspend fun classifyViaJsonDecisionOnModel(
        fastClient: OkHttpClient, key: String, keyHash: String, safeSpec: DiscoveredModel, pl: String, hasMedia: Boolean,
        offlineFlag: java.util.concurrent.atomic.AtomicBoolean? = null,
        skipModelsThisCall: MutableSet<String> = mutableSetOf()
    ): SemanticDecision? {
        val jsonUrl = discovery.modelMethodUrl(safeSpec.apiVersion, "generateContent", safeSpec.id)
        if (jsonUrl.isBlank()) {
            logger?.info("CloudRouter", "Passe 1 JSON (${safeSpec.id}) : URL :generateContent vide (apiVersion=${safeSpec.apiVersion})")
            return null
        }
        val rq = Request.Builder().url(jsonUrl)
            .addHeader("x-goog-api-key", key).post(pl.toRequestBody("application/json".toMediaType())).build()
        var jsonCode = 0
        var jsonFailure: Throwable? = null
        val t0 = System.currentTimeMillis()
        val raw = runCatching {
            fastClient.newCall(rq).execute().use { resp ->
                jsonCode = resp.code
                if (!resp.isSuccessful) null else json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
                    ?.mapNotNull { part ->
                        val po = part.jsonObject
                        if (po["thought"]?.jsonPrimitive?.booleanOrNull == true) null else po["text"]?.jsonPrimitive?.contentOrNull
                    }?.joinToString("").orEmpty()
            }
        }.onFailure { jsonFailure = it }.getOrNull().orEmpty()
        val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
        if (raw.isNotBlank()) logger?.info("CloudRouter", "Passe 1 JSON (${safeSpec.id}) : ${raw.take(500)}")

        if (raw.isNotBlank()) {
            val s = raw.indexOf('{')
            val e = raw.lastIndexOf('}')
            val obj = if (s >= 0 && e > s) runCatching { json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject }.getOrNull() else null
            if (obj != null) {
                discovery.recordOutcome(keyHash, safeSpec.id, true, lat, 200)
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
                if (intent == "CLARIFY_NEEDED") return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", needsClarification = true, needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory, visualStyle = visualStyle)
                if (intent == "VIDEO_GEN") return SemanticDecision(ModelNature.VIDEO_GEN, "SIMPLE", skillId = "__VIDEO_GEN__", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory, visualStyle = visualStyle)
                if (intent == "CREATE_TOOL") return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__CREATE_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
                if (intent == "MODIFY_TOOL") return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__MODIFY_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
                val nat = when (intent) {
                    "IMAGE_GEN" -> ModelNature.IMAGE_GEN
                    "TTS_AUDIO" -> ModelNature.TTS_AUDIO
                    else -> ModelNature.TEXT_CHAT
                }
                val preSkill = if (!hasMedia && skillId == null && needsFiles) "laya_files" else null
                val web = needsWeb && !hasMedia && comp != "TRIVIAL" && preSkill == null && skillId == null
                return SemanticDecision(nat, comp, skillId, cleanArg, imageCount, needsMemory, web, preSkill, shouldSaveMemory = shouldSaveMemory, visualStyle = visualStyle)
            }
        }
        if (jsonFailure is java.net.UnknownHostException || jsonFailure is java.net.ConnectException) offlineFlag?.set(true)
        if (jsonCode == 404 || jsonCode == 400) {
            discovery.recordOutcome(keyHash, safeSpec.id, false, lat, jsonCode)
            skipModelsThisCall += safeSpec.id
        } else if (jsonCode != 0 && jsonCode != 200) {
            discovery.recordOutcome(keyHash, safeSpec.id, false, lat, jsonCode)
        }
        if (raw.isBlank()) logger?.info("CloudRouter", "Passe 1 JSON (${safeSpec.id}) : réponse vide (HTTP $jsonCode${jsonFailure?.let { " — ${it::class.simpleName}: ${it.message?.take(200).orEmpty()}" } ?: ""})")
        else logger?.info("CloudRouter", "Passe 1 JSON (${safeSpec.id}) : JSON illisible (${raw.take(200)})")
        return null
    }

    private suspend fun selectSkillViaJson(
        apiKey: String,
        all: List<DiscoveredModel>,
        prompt: String,
        routableTools: List<RoutableToolSpec>,
        recentContext: String = "",
        skipModelsThisCall: MutableSet<String> = mutableSetOf()
    ): Triple<String, String?, Int>? {
        if (routableTools.isEmpty()) return null
        val kh = sha8(apiKey)
        val candidates = bestTextChatCandidates(all, kh).filter { it.id !in skipModelsThisCall }
        if (candidates.isEmpty()) return null
        val selectPrompt = storageGuard?.readRouterCloudExtractPrompt()?.takeIf { it.isNotBlank() } ?: return null
        val fastClient = http.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
        val skillsBlock = routableTools.joinToString("\n") { "- ${it.id} : ${it.name} — ${it.description.take(120)}" }
        val ctxBlock = if (recentContext.isNotBlank()) "\nContexte récent (résous les références comme 'le fichier' depuis ce contexte) :\n${recentContext.take(600)}\n" else ""
        val userText = "$selectPrompt\n\nCompétences disponibles :\n$skillsBlock$ctxBlock\n\nDemande : ${prompt.take(1500)}\nJSON :"

        for (textSpec in candidates) {
            val selectUrl = discovery.modelMethodUrl(textSpec.apiVersion, "generateContent", textSpec.id)
            if (selectUrl.isBlank()) continue
            val pl = buildJsonObject {
                put("contents", buildJsonArray { add(buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", userText) }) }) }) })
                put("generationConfig", buildJsonObject {
                    put("responseMimeType", "application/json")
                    put("maxOutputTokens", 2048)
                    thinkingConfigElement(textSpec)?.let { put("thinkingConfig", it) }
                })
            }.toString()
            val rq = Request.Builder().url(selectUrl)
                .addHeader("x-goog-api-key", apiKey).post(pl.toRequestBody("application/json".toMediaType())).build()
            var code = 0
            var fail: Throwable? = null
            val t0 = System.currentTimeMillis()
            val raw = runCatching {
                fastClient.newCall(rq).execute().use { resp ->
                    code = resp.code
                    if (!resp.isSuccessful) null else json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["candidates"]?.jsonArray?.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
                        ?.mapNotNull { part ->
                            val po = part.jsonObject
                            if (po["thought"]?.jsonPrimitive?.booleanOrNull == true) null else po["text"]?.jsonPrimitive?.contentOrNull
                        }?.joinToString("").orEmpty()
                }
            }.onFailure { fail = it }.getOrNull().orEmpty()
            val lat = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            if (fail is java.net.UnknownHostException || fail is java.net.ConnectException) break
            if (code == 404 || code == 400) {
                discovery.recordOutcome(kh, textSpec.id, false, lat, code)
                skipModelsThisCall += textSpec.id
                logger?.info("CloudRouter", "selectSkillViaJson (${textSpec.id}) : HTTP $code")
                continue
            }
            if (code != 200 || raw.isBlank()) {
                if (code != 0) discovery.recordOutcome(kh, textSpec.id, false, lat, code)
                logger?.info("CloudRouter", "selectSkillViaJson (${textSpec.id}) : vide (HTTP $code)")
                continue
            }
            val s = raw.indexOf('{')
            val e = raw.lastIndexOf('}')
            if (s < 0 || e <= s) {
                logger?.info("CloudRouter", "selectSkillViaJson (${textSpec.id}) : JSON tronqué (${raw.take(150)})")
                continue
            }
            val obj = runCatching { json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject }.getOrNull() ?: continue
            val skillId = obj["skillId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: run {
                discovery.recordOutcome(kh, textSpec.id, true, lat, 200)
                return null
            }
            if (routableTools.none { it.id == skillId }) continue
            discovery.recordOutcome(kh, textSpec.id, true, lat, 200)
            val cleanArg = obj["cleanArg"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val imageCount = obj["imageCount"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 20) ?: 1
            return Triple(skillId, cleanArg, imageCount)
        }
        return null
    }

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
        val useSysField = discovery.supportsSystemInstruction(spec.apiVersion)
        if (sys.isNotBlank() && useSysField) {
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
                    add(buildJsonObject { put("text", if (sys.isNotBlank() && !useSysField) "Instructions : $sys\n\n$prompt" else prompt) })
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

    /** Détail d'erreur quota Google lu dans `error.details[]`. */
    private data class QuotaErrorInfo(val perDay: Boolean, val retryDelayMs: Long?)

    /** Parse une durée `"60s"` / `"60.5s"` (RetryInfo) en millisecondes. */
    private fun parseRetryDelayValue(s: String): Long? {
        val m = Regex("""(\d+)(?:\.\d+)?s""").find(s.trim()) ?: return null
        val sec = m.groupValues[1].toLongOrNull() ?: return null
        return (sec * 1000L).coerceIn(2_000L, 120_000L)
    }

    /**
     * Quota appris depuis le corps d'erreur Google : un `QuotaFailure`
     * dont une violation a `quotaMetric` / `quotaId` contenant `PerDay`
     * signale un quota journalier ; un `RetryInfo` porte le délai de
     * reprise. Zéro devinette par sous-chaînes dans le texte d'erreur.
     */
    private fun parseQuotaError(rawBody: String): QuotaErrorInfo {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return QuotaErrorInfo(false, null)
        val details = root["error"]?.jsonObject?.get("details")?.jsonArray.orEmpty()
        var perDay = false
        var retryMs: Long? = null
        for (d in details) {
            val obj = d.jsonObject
            val type = obj["@type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if ("QuotaFailure" in type) {
                for (v in obj["violations"]?.jsonArray.orEmpty()) {
                    val vo = v.jsonObject
                    val metric = vo["quotaMetric"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val qid = vo["quotaId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if ("PerDay" in metric || "PerDay" in qid) perDay = true
                }
            }
            if ("RetryInfo" in type) {
                obj["retryDelay"]?.jsonPrimitive?.contentOrNull?.let { retryMs = parseRetryDelayValue(it) }
            }
        }
        return QuotaErrorInfo(perDay, retryMs ?: parseRetryDelayMs(rawBody))
    }

    /**
     * Prochaine réinitialisation journalière : minuit Pacifique
     * (fuseau des quotas Google) ; repli 09:00 Europe/Paris le lendemain.
     */
    private fun nextDailyResetMs(): Long {
        return runCatching {
            val nowPt = ZonedDateTime.now(pacificZone)
            nowPt.toLocalDate().plusDays(1).atStartOfDay(pacificZone).toInstant().toEpochMilli()
        }.getOrElse {
            val paris = ZoneId.of("Europe/Paris")
            val nowParis = ZonedDateTime.now(paris)
            nowParis.toLocalDate().plusDays(1).atTime(9, 0).atZone(paris).toInstant().toEpochMilli()
        }
    }

    /**
     * État de quota APPRIS d'une erreur HTTP : 429 PerDay → blocage
     * journalier jusqu'à la prochaine réinitialisation (clé concernée
     * seulement, l'état est par couple clé+modèle) ; 429 sinon →
     * reprise après RetryInfo ou 60 s ; autres codes → null (pas de
     * blocage, l'appelant gère le cas).
     */
    private fun learnedQuotaState(
        st: AiModelStateEntity, ptDay: String, code: Int, rawBody: String
    ): AiModelStateEntity? {
        if (code != 429) return null
        val q = parseQuotaError(rawBody)
        return if (q.perDay) {
            st.copy(pacificDay = ptDay, dailyBlocked = true, cooldownUntilMs = nextDailyResetMs())
        } else {
            st.copy(pacificDay = ptDay, cooldownUntilMs = System.currentTimeMillis() + (q.retryDelayMs ?: 60_000L))
        }
    }

    /**
     * Exécute une requête Gemini en réessayant LE MÊME modèle + clé sur
     * HTTP 503 : backoff exponentiel + jitter (base 1 s × 2^tentative +
     * aléatoire < 1 s, max 3 tentatives) avant de passer à la clé
     * suivante. Les autres codes et les erreurs réseau sortent aussitôt.
     */
    private suspend fun executeGeminiWith503Retry(rq: Request): Result<Pair<Int, String>> {
        var attempt = 0
        while (true) {
            val res = runCatching { callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() } }
            val code = res.getOrNull()?.first
            if (code == 503 && attempt < 3) {
                val backoffMs = (1000L shl attempt) + Random.nextLong(0L, 1000L)
                logger?.info("CloudRouter", "HTTP 503 — nouvel essai ${attempt + 1}/3 après ${backoffMs}ms")
                delay(backoffMs)
                attempt++
                continue
            }
            return res
        }
    }

    /**
     * Génération texte en streaming SSE réel (`:streamGenerateContent`
     * + `?alt=sse`, URL dérivée du document de découverte) : le flux
     * est lu ligne par ligne, chaque `data: {...}` extrait son delta
     * de texte, `onToken(delta)` est invoqué en direct et le texte
     * complet est accumulé. Renvoie null en cas d'échec (non-200,
     * parse impossible, flux vide) : l'appelant replie alors sur
     * l'appel `:generateContent` non-streaming.
     */
    private fun streamGeminiText(
        url: String, apiKey: String, payload: String, onToken: ((String) -> Unit)?
    ): String? {
        val rq = Request.Builder().url(url).addHeader("x-goog-api-key", apiKey)
            .post(payload.toRequestBody("application/json".toMediaType())).build()
        return runCatching {
            sseClient.newCall(rq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val source = resp.body?.source() ?: return@runCatching null
                val acc = StringBuilder()
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val data = trimmed.removePrefix("data:").trim()
                    if (data.isEmpty() || data == "[DONE]") continue
                    val delta = runCatching {
                        json.parseToJsonElement(data).jsonObject["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                            ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                            ?.mapNotNull { part ->
                                val obj = part.jsonObject
                                if (obj["thought"]?.jsonPrimitive?.booleanOrNull == true) null
                                else obj["text"]?.jsonPrimitive?.contentOrNull
                            }?.joinToString("").orEmpty()
                    }.getOrDefault("")
                    if (delta.isNotEmpty()) {
                        acc.append(delta)
                        onToken?.invoke(delta)
                    }
                }
                acc.toString().takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    /**
     * Embedding d'un texte via la méthode `embedContent` dérivée du
     * document de découverte (aucune URL en dur). Sert à l'embedder
     * mémoire (rappel hybride : FTS5 + cosinus sur les embeddings).
     */
    suspend fun embedText(text: String): FloatArray? = withContext(Dispatchers.IO) {
        val clean = text.trim()
        if (clean.isBlank()) return@withContext null
        val keys = vault.getGeminiApiKeys()
        if (keys.isEmpty()) return@withContext null
        for (key in keys) {
            val embSpec = discovery.discoverAllModels(key)
                .firstOrNull { it.nature == ModelNature.EMBEDDING || "embedContent" in it.supportedMethods }
                ?: continue
            val embUrl = discovery.modelMethodUrl(embSpec.apiVersion, "embedContent", embSpec.id)
            if (embUrl.isBlank()) continue
            val pl = buildJsonObject {
                put("model", "models/${embSpec.id}")
                put("content", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", clean.take((embSpec.inputLimit * 2).coerceAtLeast(512))) })
                    })
                })
            }.toString()
            val rq = Request.Builder().url(embUrl).addHeader("x-goog-api-key", key)
                .post(pl.toRequestBody("application/json".toMediaType())).build()
            val vec = runCatching {
                http.newCall(rq).execute().use { r ->
                    if (!r.isSuccessful) null else json.parseToJsonElement(r.body?.string().orEmpty())
                        .jsonObject["embedding"]?.jsonObject?.get("values")?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.floatOrNull }?.toFloatArray()
                }
            }.getOrNull()
            if (vec != null && vec.isNotEmpty()) return@withContext vec
        }
        null
    }

    fun keyHash8(apiKey: String): String = sha8(apiKey)
    private fun sha8(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(8)
}
