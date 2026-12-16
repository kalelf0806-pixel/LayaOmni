package com.bennoura.laya.core.ai

import android.util.Base64
import com.bennoura.laya.core.db.AiModelStateEntity
import com.bennoura.laya.core.db.AiQuotaDao
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.LayaLogger
import com.bennoura.laya.core.storage.StorageGuard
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
import java.io.ByteArrayOutputStream
import java.io.File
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
    val generatedAudioPath: String? = null,
    val skillDispatchId: String? = null,
    /** Argument propre extrait par la Passe 1 (décision sémantique) pour le skill dispatché. */
    val cleanArg: String? = null,
    val preSkillId: String? = null,
    val webContextUsed: String? = null,
    val needsClarification: Boolean = false
)

/**
 * Décision sémantique de la Passe 1 — identique en Cloud (Gemini Decision)
 * et en Local (Gemma Decision). Aucun mot-clé, aucune regex d'intention :
 * l'intention, le skill et son argument sont compris par le sens de la
 * phrase, via le modèle décisionnel configuré.
 */

data class SemanticDecision(
    val nature: ModelNature,
    val complexity: String,
    val skillId: String? = null,
    /** Argument propre extrait de la phrase pour le skill (ex. « 42 * 18 »). */
    val cleanArg: String? = null,
    val needsMemory: Boolean = false,
    val needsWeb: Boolean = false,
    val preSkillId: String? = null,
    val needsClarification: Boolean = false,
    val isCoding: Boolean = false,
    /** Fait durable à mémoriser (Passe 1) — consommé par la ViewModel. */
    val shouldSaveMemory: Boolean = false,
)

class UnifiedAiRouter(
    private val http: OkHttpClient,
    private val vault: SecretVault,
    private var quotaDao: AiQuotaDao,
    private val discovery: DynamicModelDiscovery,
    private val localGemmaProvider: () -> LocalGemmaEngine,
    private val logger: LayaLogger? = null,
    /** Passe 1 sémantique locale (Gemma Decision) — null si indisponible. */
    private val localDecisionProvider: (() -> LocalGemmaDecision)? = null,
    /** Lecture des prompts de routage externalisés (System/prompts/). */
    private val storageGuard: StorageGuard? = null
) {
    /**
     * Bascule Room (étape 4) : quand la base passe de la RAM au
     * disque, le routeur pointe son quotaDao vers la nouvelle base
     * sans être reconstruit — tous les appelants gardent la même
     * instance du routeur.
     */
    private fun isInteractionsAgent(spec: DiscoveredModel): Boolean {
        val m = spec.supportedMethods
        return "generateContent" in m &&
            "createCachedContent" !in m &&
            "batchGenerateContent" !in m &&
            spec.inputLimit >= 1_000_000
    }

    fun rebindQuotaDao(dao: AiQuotaDao) { quotaDao = dao }

    private val json = Json { ignoreUnknownKeys = true }
    private val pacificZone = ZoneId.of("America/Los_Angeles")
    private val versionRegex = Regex("""(\d+(?:\.\d+)?)""")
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

    /** Nombre de clés Gemini configurées dans le coffre, sans exposer leurs secrets. */
    fun availableGeminiApiKeyCount(): Int = vault.getGeminiApiKeys().size

    /** Couple modèle/version commun à toutes les clés, pour une symétrie stricte. */
    suspend fun commonGeminiModelPin(): Pair<String, String>? = withContext(Dispatchers.IO) {
        val keys = vault.getGeminiApiKeys()
        if (keys.isEmpty()) return@withContext null
        val modelsByKey = keys.map { key ->
            discovery.discoverGeminiModels(
                key,
                preferQuality = true,
                forceRefresh = false,
                keyHash = sha8(key),
                preferHighRpd = false
            )
        }
        val first = modelsByKey.firstOrNull().orEmpty()
        first.filter { candidate ->
            modelsByKey.drop(1).all { models -> models.any { it.id == candidate.id && it.apiVersion == candidate.apiVersion } }
        }.maxByOrNull { it.dynamicScore }?.let { it.id to it.apiVersion }
    }

    suspend fun generatePinned(
        prompt: String,
        modelId: String,
        keyIndex: Int,
        pinnedModelApiVersion: String,
        systemInstruction: String = "",
        temperature: Double = 0.2
    ): Result<RouterResponse> {
        if (vault.getExecutionMode() == ExecutionMode.LOCAL_ONLY) {
            return Result.failure(IllegalStateException("Le débat multi-clés Gemini est indisponible en mode Local uniquement."))
        }
        if (modelId.isBlank() || pinnedModelApiVersion.isBlank() || keyIndex !in vault.getGeminiApiKeys().indices) {
            return Result.failure(IllegalArgumentException("Modèle commun ou index de clé Gemini invalide."))
        }
        return generate(
            prompt = prompt,
            systemInstruction = systemInstruction,
            mode = AiMode.HIGH_QUALITY,
            temperature = temperature,
            allowLocalFallback = false,
            pinnedKeyIndex = keyIndex,
            pinnedModelId = modelId,
            pinnedModelApiVersion = pinnedModelApiVersion
        )
    }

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
        decision: SemanticDecision? = null,
        /** Force une clé précise pour les traitements scientifiques multi-clés. */
        pinnedKeyIndex: Int? = null,
        /** Force le même modèle Gemini sur toutes les clés d'un débat. */
        pinnedModelId: String? = null,
        /** Force aussi la même version API Gemini sur chaque clé. */
        pinnedModelApiVersion: String? = null
    ): Result<RouterResponse> = withContext(Dispatchers.IO) {
        val globalMode = vault.getExecutionMode()
        val hintQ = routingHintQuery.ifBlank { prompt }

        // Pipeline sémantique en 2 passes (identique Cloud et Local) :
        // la Passe 1 (décision) est déjà faite par l'appelant si `decision`
        // est fourni, sinon elle est calculée ici. Aucune détection par
        // mot-clé/regex : l'intention vient du modèle décisionnel.
        val modelDecision = if (decision != null) decision else if (enableOrchestrator && !jsonOutput && hintQ.isNotBlank() && mode == AiMode.FAST_ECONOMY) {
            runCatching { decide(hintQ, routableTools, hasAttachments) }.getOrNull()
        } else null
        // Never dispatch a math skill merely because the model copied a prompt example.
        // Apply the same guard to supplied decisions and decisions produced locally or in Cloud.
        val dec = modelDecision?.let { candidate ->
            if (candidate.skillId == "matlab_calc" && !isExplicitMatlabRequest(hintQ)) {
                candidate.copy(nature = ModelNature.TEXT_CHAT, skillId = null, cleanArg = null, preSkillId = null)
            } else candidate
        }

        if (mode == AiMode.OFFLINE_LOCAL || globalMode == ExecutionMode.LOCAL_ONLY) {
            onProgress?.invoke("Pipeline Local Gemma 4...")
            if (dec?.needsClarification == true) {
                return@withContext Result.success(RouterResponse("", "Gemma Decision", needsClarification = true))
            }
            if (dec?.skillId == "__CREATE_TOOL__" || dec?.skillId == "__MODIFY_TOOL__") {
                return@withContext Result.success(RouterResponse("", "Gemma Decision", skillDispatchId = dec.skillId, cleanArg = dec.cleanArg))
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
            if (dec.skillId != null) {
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
        // Une décision sémantique COMPLÈTE (score de complexité >= 1,5
        // converti en COMPLEX pendant la Passe 1) déclenche une vérification
        // explicite avant rédaction. Le texte accompagne tous les fournisseurs
        // Cloud (Gemini, Groq, OpenRouter) sans modifier le mode Local.
        val checkedEffectivePrompt = if (dec?.complexity == "COMPLEX") {
            effectivePrompt + "\n\n" + """
                AUTO-VÉRIFICATION CRITIQUE OBLIGATOIRE AVANT LA RÉPONSE FINALE :
                - Recalcule indépendamment les résultats numériques et vérifie les étapes de calcul.
                - Contrôle la cohérence dimensionnelle et toutes les unités physiques.
                - Vérifie les hypothèses, les invariants logiques et les conditions limites.
                - Recherche les contradictions entre les prémisses et la conclusion.
                - Si une vérification échoue ou si une donnée manque, signale explicitement l'incertitude au lieu d'inventer.
                Effectue cette vérification en interne puis rédige une réponse claire et traçable.
            """.trimIndent()
        } else effectivePrompt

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

        if (apiKeys.isNotEmpty() && (dec?.isCoding == true || (dec?.complexity == "COMPLEX" && dec.isCoding)) && !jsonOutput && encodedMedia.isEmpty() && pinnedKeyIndex == null && pinnedModelId.isNullOrBlank()) {
            val agentSpec = apiKeys.firstNotNullOfOrNull { k ->
                discovery.discoverAllModels(k).filter { isInteractionsAgent(it) }.maxByOrNull { it.id }
            }
            if (agentSpec != null) {
                onProgress?.invoke("Agent Interactions (${agentSpec.id})...")
                val interHost = listOf("generativelanguage", "googleapis", "com").joinToString(".")
                val interUrl = "https://$interHost/${agentSpec.apiVersion}/interactions"
                val fullInput = if (systemInstruction.isNotBlank()) "Instructions:\n${systemInstruction.take(4000)}\n\nDemande:\n$checkedEffectivePrompt" else checkedEffectivePrompt
                val interPl = buildJsonObject {
                    put("agent", agentSpec.id)
                    put("environment", buildJsonObject { put("type", "remote") })
                    put("input", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", fullInput) }) })
                }.toString()
                for ((kIdx, apiKey) in apiKeys.withIndex()) {
                    val rq = Request.Builder().url(interUrl).addHeader("x-goog-api-key", apiKey).post(interPl.toRequestBody("application/json".toMediaType())).build()
                    val out = runCatching { callClient.newCall(rq).execute().use { it.code to it.body?.string().orEmpty() } }.getOrNull() ?: continue
                    if (out.first == 200 && out.second.isNotBlank()) {
                        val root = runCatching { json.parseToJsonElement(out.second).jsonObject }.getOrNull()
                        val text = root?.get("steps")?.jsonArray?.mapNotNull { st ->
                            val o = st.jsonObject
                            if (o["type"]?.jsonPrimitive?.contentOrNull == "model_output") {
                                o["content"]?.jsonArray?.mapNotNull { c -> c.jsonObject["text"]?.jsonPrimitive?.contentOrNull }?.joinToString("")
                            } else null
                        }?.joinToString("
")?.trim().orEmpty()
                        if (text.isNotBlank()) {
                            val keyTag = if (apiKeys.size > 1) " [Clé #${kIdx + 1}]" else ""
                            return@withContext Result.success(RouterResponse(text, "${agentSpec.id}$keyTag", webContextUsed = webCtxUsed))
                        }
                    } else {
                        logger?.info("CloudRouter", "Interactions HTTP ${out.first} (${agentSpec.id} [Clé #${kIdx + 1}]) : ${out.second.take(160)}")
                    }
                }
            }
        }

        if (apiKeys.isNotEmpty()) {
            val estInputTokens = (checkedEffectivePrompt.length + systemInstruction.length + history.sumOf { it.text.length }) / 3 + encodedMedia.size * 512
            val statesMap = quotaDao.getAllStates().associateBy { it.modelKey }
            val nowMs = System.currentTimeMillis()

            data class KeyModelCandidate(
                val keyIdx: Int, val apiKey: String, val keyHash: String, val spec: DiscoveredModel,
                val st: AiModelStateEntity, val hist: List<QuotaCallEntry>, val needWaitMs: Long, val rankScore: Double
            )

            val candidates = apiKeys.flatMapIndexed { kIdx, apiKey ->
                if (pinnedKeyIndex != null && kIdx != pinnedKeyIndex) return@flatMapIndexed emptyList()
                val kh = sha8(apiKey)
                discovery.discoverGeminiModels(apiKey, preferQuality = effectivePreferQuality, forceRefresh = false, keyHash = kh, preferHighRpd = preferHighRpd)
                    .mapNotNull { spec ->
                        if (!pinnedModelId.isNullOrBlank() && spec.id != pinnedModelId) return@mapNotNull null
                        if (!pinnedModelApiVersion.isNullOrBlank() && spec.apiVersion != pinnedModelApiVersion) return@mapNotNull null
                        val lowId = spec.id.lowercase()
                        if (isInteractionsAgent(spec)) return@mapNotNull null
                        if ((encodedMedia.isNotEmpty() || estInputTokens > 8_000) && "gemma" in lowId) return@mapNotNull null
                        if (preferHighRpd && "31b" in lowId) return@mapNotNull null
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
            }.sortedWith(compareBy<KeyModelCandidate> { "gemma" in it.spec.id.lowercase() }.thenByDescending { it.rankScore })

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

                if (checkedEffectivePrompt.length > safeChunkChars && encodedMedia.isEmpty() && !jsonOutput) {
                    val chunks = splitTextByBudget(checkedEffectivePrompt, safeChunkChars)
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
                val pl = buildGeminiPayload(cand.spec, systemInstruction, history, checkedEffectivePrompt, encodedMedia, temperature, jsonOutput)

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
                        if (code == 404 || (code == 400 && "is not enabled for models/" in rawBody)) {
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
        if (!offlineDetected && encodedMedia.isEmpty() && pinnedKeyIndex == null && pinnedModelId.isNullOrBlank()) {
            val groqKey = vault.getGroqKey()
            if (groqKey.isNotBlank()) {
                val groqBase = discovery.normalizeOpenAiBaseUrl(vault.getGroqBaseUrl())
                onProgress?.invoke("Fallback 1 : Groq (0-token discovery)...")
                callOpenAiCompatCascade(
                    providerTag = "groq", displayPrefix = "Groq", baseUrl = groqBase, apiKey = groqKey,
                    filterFreeOnly = false, systemInstruction = systemInstruction, history = history,
                    prompt = checkedEffectivePrompt, temperature = temperature, jsonOutput = jsonOutput,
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
                    prompt = checkedEffectivePrompt, temperature = temperature, jsonOutput = jsonOutput,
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
            localDecisionProvider?.invoke()?.decide(query, hasMedia)
                ?: SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE")
        } else {
            // Orchestrateur non configuré : ne jamais retomber en
            // TEXT_CHAT par défaut — premier modèle de décision sain,
            // sinon premier modèle TEXT_CHAT rapide découvert sur les clés.
            val chosenOrchestrator = vault.getOrchestratorModelId().ifBlank {
                apiKeys.firstNotNullOfOrNull { k -> discovery.discoverAllModels(k).filter { it.nature == ModelNature.DECISION }.maxByOrNull { it.id }?.id } ?: "gemini-decision-1"
            }.ifBlank {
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
                    val eq = buildJsonObject { questionsObj.forEach { (k, v) -> put(k, v) }; if (!hasMedia && routableTools.isNotEmpty()) put("selected_skill", buildJsonObject { put("type", "choice"); put("instructions", "If nature is USE_SKILL, pick the best matching tool ID; else NONE."); put("criteria", buildJsonObject { put("NONE", "No tool needed."); routableTools.take(250).forEach { t -> put(t.id, "${t.name}: ${t.description.take(140)}") } }) }) }
                    put("input", buildJsonArray { add(buildJsonObject { put("type", "text"); put("text", prompt.take((routerSpec.inputLimit * 2).coerceAtLeast(1024))) }) })
                    put("questions", eq)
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
                    if (natStr == "CLARIFY_NEEDED" || natConf < confTh) return SemanticDecision(ModelNature.TEXT_CHAT, comp, needsClarification = true, needsMemory = needsMemory, shouldSaveMemory = shouldSave)
                    // USE_SKILL = second temps JSON léger — sélection du
                    // skill + cleanArg sur le meilleur
                    // TEXT_CHAT (un modèle DECISION ne fait pas de
                    // :generateContent). Échec de sélection → bascule JSON.
                    if (natStr == "USE_SKILL") {
                        if (hasMedia) return SemanticDecision(ModelNature.TEXT_CHAT, comp, null, prompt, needsMemory = needsMemory, shouldSaveMemory = shouldSave, needsWeb = false)
                        val direct = extractChoiceAnswer(parsed["selected_skill"]).takeIf { it.isNotBlank() && it != "NONE" && routableTools.any { t -> t.id == it } }
                        var selected: Pair<String, String?>? = direct?.let { it to prompt }
                        if (selected == null) {
                            for (altKey in apiKeys) {
                                if (altKey == key) continue
                                val altAll = discovery.discoverAllModels(altKey)
                                selected = runCatching { selectSkillViaJson(altKey, altAll, prompt, routableTools, recentContext, skipModelsThisCall) }.getOrNull()
                                if (selected != null) break
                            }
                        }
                        if (selected != null) {
                            return SemanticDecision(ModelNature.TEXT_CHAT, comp, selected.first, selected.second ?: prompt, needsMemory = needsMemory, shouldSaveMemory = shouldSave, needsWeb = false)
                        }
                        if (fileProb >= filesTh && routableTools.any { it.id == "laya_files" }) {
                            val arg = if (recentContext.isNotBlank()) "Contexte récent :\n$recentContext\n\nDemande : $prompt" else prompt
                            return SemanticDecision(ModelNature.TEXT_CHAT, comp, "laya_files", arg, needsMemory = needsMemory, shouldSaveMemory = shouldSave, needsWeb = false)
                        }
                        val jsonSpec = bestTextChatSpec(all, kh) ?: continue
                        classifyViaJsonDecision(key, jsonSpec, all, prompt, hasMedia, routableTools, recentContext, skipModelsThisCall)?.let { return it }
                        continue
                    }
                    val nat = when (natStr) {
                        "TTS_AUDIO" -> ModelNature.TTS_AUDIO
                        "CREATE_TOOL" -> return SemanticDecision(ModelNature.TEXT_CHAT, comp, skillId = "__CREATE_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSave)
                        "MODIFY_TOOL" -> return SemanticDecision(ModelNature.TEXT_CHAT, comp, skillId = "__MODIFY_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSave)
                        else -> ModelNature.TEXT_CHAT
                    }
                    val preSkill = if (!hasMedia && fileProb >= filesTh) "laya_files" else null
                    val needsWeb = (webProb >= webTh) && !hasMedia && comp != "TRIVIAL" && preSkill == null
                    // La demande complète est conservée pour TTS ; les autres
                    // intents sans skill n'ont pas besoin d'un argument séparé.
                    val cleanArg = if (preSkill != null || nat == ModelNature.TTS_AUDIO) prompt else null
                    return SemanticDecision(nat, comp, null, cleanArg, needsMemory = needsMemory, shouldSaveMemory = shouldSave, needsWeb = needsWeb, preSkillId = preSkill)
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
        val skillsBlock = put("category", buildJsonObject {
                        put("type", "choice")
                        put("instructions", "Select the exact Google AI Studio model category required to fulfill this request.")
                        put("criteria", buildJsonObject {
                            put("TEXT_OUTPUT", "Modèles de sortie de texte : conversation, explication, raisonnement, synthèse ou analyse textuelle.")
                            put("AGENTS", "Agents autonomes : programmation, écriture/exécution de code, fichiers ou recherche approfondie multi-étapes (Antigravity, Deep Research).")
                            put("LIVE_API", "API Live : session vocale bidirectionnelle en temps réel ou traduction simultanée en direct.")
                            put("MULTIMODAL_GENERATIVE", "Modèles génératifs multimodaux : synthèse vocale TTS audio, création d image ou musique.")
                            put("SPECIALIZED_MODELS", "Autres modèles spécialisés : robotique spatiale (Robotics ER), contrôle d interface (Computer Use) ou embeddings.")
                        })
                    })
                    put("maps_grounding", buildJsonObject {
                        put("type", "noul")
                        put("instructions", "Does this request require geographic grounding, places, addresses, routes, or local map context?")
                    })
                    if (!hasMedia && routableTools.isNotEmpty()) {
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
                val needsMemory = obj["needsMemory"]?.jsonPrimitive?.booleanOrNull == true
                val shouldSaveMemory = obj["shouldSaveMemory"]?.jsonPrimitive?.booleanOrNull == true
                val needsWeb = obj["needsWeb"]?.jsonPrimitive?.booleanOrNull == true
                val needsFiles = obj["needsFiles"]?.jsonPrimitive?.booleanOrNull == true
                val comp = obj["complexity"]?.jsonPrimitive?.contentOrNull?.let { if (it in setOf("TRIVIAL", "COMPLEX")) it else "SIMPLE" } ?: "SIMPLE"
                if (intent == "CLARIFY_NEEDED") return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", needsClarification = true, needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
                if (intent == "CREATE_TOOL") return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__CREATE_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
                if (intent == "MODIFY_TOOL") return SemanticDecision(ModelNature.TEXT_CHAT, "SIMPLE", skillId = "__MODIFY_TOOL__", needsMemory = needsMemory, shouldSaveMemory = shouldSaveMemory)
                val nat = when (intent) {
                    "TTS_AUDIO" -> ModelNature.TTS_AUDIO
                    else -> ModelNature.TEXT_CHAT
                }
                val preSkill = if (!hasMedia && skillId == null && needsFiles) "laya_files" else null
                val web = needsWeb && !hasMedia && comp != "TRIVIAL" && preSkill == null && skillId == null
                return SemanticDecision(nat, comp, skillId, cleanArg, needsMemory = needsMemory, needsWeb = web, preSkillId = preSkill, shouldSaveMemory = shouldSaveMemory)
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
    ): Pair<String, String?>? {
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
            return Pair(skillId, cleanArg)
        }
        return null
    }

    internal fun fetchFreeWebContext(query: String): String =
        WebSearchEngine.search(webClient, query, vault.getTavilyApiKey())

    private suspend fun runLocal(sys: String, prompt: String, keepConv: Boolean, media: List<MultimodalMedia>): Result<RouterResponse> {
        val localAtts = media.mapNotNull { m ->
            when {
                m.mimeType.startsWith("image/") -> LocalAttachment(m.file.absolutePath, AttachmentKind.IMAGE, m.displayName)
                m.mimeType.startsWith("audio/") -> LocalAttachment(m.file.absolutePath, AttachmentKind.AUDIO, m.displayName)
                else -> null
            }
        }
        return localGemmaProvider().generate(sys, prompt, keepConversation = keepConv, attachments = localAtts).map {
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
                .filter { it.nature == ModelNature.EMBEDDING || "embedContent" in it.supportedMethods } ?: continue.maxByOrNull { m -> m.id } ?: continue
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
