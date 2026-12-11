package com.bennoura.laya.core.ai

import android.os.Environment

import com.bennoura.laya.core.db.AiModelStateEntity
import com.bennoura.laya.core.db.AiQuotaDao
import com.bennoura.laya.core.storage.LayaLogger
import com.bennoura.laya.core.storage.StorageGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable
enum class ProviderKind { GEMINI, OPENAI_COMPAT, LOCAL_LITERT }
@Serializable
enum class ModelNature { DECISION, TEXT_CHAT, IMAGE_GEN, TTS_AUDIO, MUSIC_AUDIO, LIVE_BIDI, VIDEO_GEN, EMBEDDING, SPECIALIZED }

@Serializable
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

/**
 * Document de découverte publié par Google pour une version de l'API :
 * `version`, `baseUrl`, `servicePath` et les méthodes exposées
 * (`resources.models.methods`, noms → chemins). C'est la SEULE source
 * des versions et des chemins d'endpoints — rien n'est deviné.
 */
@Serializable
data class ApiVersionDoc(
    val version: String,
    val discoveryRestUrl: String,
    val baseUrl: String,
    val servicePath: String,
    val methods: Map<String, String> = emptyMap(),
    /** `systemInstruction` déclaré dans `schemas.GenerateContentRequest` du doc (vrai pour v1/v1beta/v1alpha publiés). */
    val supportsSystemInstruction: Boolean = true
)

/** Cache persistant (`Memoire/discovered_models.json`) : docs + modèles. */
@Serializable
data class DiscoveredModelsCache(
    val updatedAtMs: Long,
    val versions: List<ApiVersionDoc> = emptyList(),
    val models: List<DiscoveredModel> = emptyList()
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

/**
 * Découverte des modèles à la source — ZÉRO version / modèle / serveur
 * deviné : les sources vivent en config (`defaults.json` /
 * `laya_settings.json`, lues via le coffre) et sont injectées ici.
 * Aucune boucle de versions, aucun seed, aucune URL en dur.
 * Hors-ligne, seuls les docs et modèles du cache persistant
 * (`Memoire/discovered_models.json`) sont utilisés.
 *
 * Les valeurs par défaut vides signifient « source non configurée » :
 * l'appel historique `DynamicModelDiscovery(http, storageGuard)` reste
 * compilable mais ne découvre rien tant qu'AppContainer n'injecte pas
 * les valeurs du coffre.
 */
class DynamicModelDiscovery(
    private val http: OkHttpClient,
    private val storageGuard: StorageGuard? = null,
    private val discoveryDirectoryUrl: String = "",
    private val discoveryApiName: String = "",
    private val discoveryDocUrls: List<String> = emptyList(),
    private val discoveryMaxPages: Int = 0,
    private val decisionsEndpointPath: String = "",
    /** Journal partagé si AppContainer l'injecte ; sinon construit sur le StorageGuard (même `laya_debug.log`). */
    private val logger: LayaLogger? = null
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val versionRegex = Regex("""(\d+(?:\.\d+)?)""")
    private val probeClient = http.newBuilder().readTimeout(12, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
    /** Journal diagnostics — jamais de clé API dans les messages. */
    private val log: LayaLogger? by lazy { logger ?: storageGuard?.let { LayaLogger(it) } }

    private val cacheByKey = ConcurrentHashMap<String, Pair<Long, List<DiscoveredModel>>>()
    /** Dernier inventaire de modèles connu (toutes clés confondues), pour la sonde de version décisions. */
    @Volatile private var lastDiscoveredModels: List<DiscoveredModel> = emptyList()
    private val openAiCache = ConcurrentHashMap<String, Pair<Long, List<DiscoveredModel>>>()
    @Volatile var liveAudioModels: List<String> = emptyList()
        private set
    /** Versions réellement publiées dans un document de découverte fetché. */
    @Volatile var activeApiVersions: List<String> = emptyList()
        private set
    /** Documents de découverte par version (baseUrl, chemins des méthodes). */
    @Volatile private var docByVersion: Map<String, ApiVersionDoc> = emptyMap()
    @Volatile private var lastVersionScanMs: Long = 0L
    /**
     * Orchestrateur choisi par l'utilisateur (`orchestratorModelId` des
     * réglages) : ce modèle est traité comme DECISION même si ses
     * méthodes découvertes ne listent pas `createDecision`. À poser par
     * AppContainer depuis le coffre (`vault.getOrchestratorModelId()`).
     */
    @Volatile var orchestratorModelId: String = ""

    private val markovStats = ConcurrentHashMap<String, MarkovPairStats>()
    private val markovFile: File by lazy {
        val dir = storageGuard?.memoireDir ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "LayaOmni/Memoire").apply { mkdirs() }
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

    /**
     * Rafraîchit les versions d'API réellement publiées (garde TTL 15 min).
     * (1) L'annuaire configuré est interrogé : ses `items[]` publient les
     * `discoveryRestUrl` des API. (2) Chaque document de découverte
     * (URLs configurées + celles de l'annuaire) est fetché et parsé :
     * `version`, `baseUrl`, `servicePath`, méthodes des modèles. Un
     * fetch partiel ne fait perdre aucune version connue : les docs
     * frais fusionnent avec les docs connus (cache persistant ou fetch
     * précédent), les frais gagnent en cas de conflit — sinon un doc
     * en échec transitoire ferait perdre sa `baseUrl` à
     * `decisionUrlFor` et le cache persistant serait réécrit dégradé.
     * Aucun seed, aucune boucle de versions devinées, aucune URL en dur.
     * En échec total (hors-ligne), l'état précédent est conservé ; sans
     * état, la liste reste vide (le cache persistant prend le relais
     * dans `discoverAllModels`).
     */
    suspend fun refreshActiveApiVersions(force: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastVersionScanMs) < 900_000L && activeApiVersions.isNotEmpty()) {
            return@withContext activeApiVersions
        }
        val directoryUrls = fetchDirectoryDocUrls()
        val docUrls = (discoveryDocUrls + directoryUrls).distinct().filter { it.isNotBlank() }
        val docs = coroutineScope {
            docUrls.map { url ->
                async {
                    val parsed = fetchDiscoveryDoc(url)?.let { parseDiscoveryDoc(it, url) }
                    if (parsed == null) {
                        log?.info("Discovery", "Doc de découverte inaccessible ou illisible : $url")
                    }
                    parsed
                }
            }.awaitAll()
        }.filterNotNull()
        if (docs.isNotEmpty()) {
            // Fusion, jamais de remplacement sec (voir KDoc) : base =
            // union des docs en mémoire et de ceux du cache persistant
            // (les frais gagnent ensuite en cas de conflit).
            val freshVersions = docs.map { it.version }.toSet()
            val inMemoryDocs = docByVersion.values.toList()
            val cachedDocs = loadPersistedCache()?.versions.orEmpty()
            val baseDocs = (inMemoryDocs + cachedDocs).distinctBy { it.version }
            val kept = baseDocs.filter { it.version !in freshVersions }
            val merged = docs + kept
            docByVersion = merged.associateBy { it.version }
            activeApiVersions = merged.map { it.version }.distinct()
            lastVersionScanMs = now
            log?.info("Discovery", "Versions actives : ${activeApiVersions.joinToString(", ")} (annuaire : ${directoryUrls.size} URL(s), docs frais : ${docs.size}, conservés : ${kept.size})")
        } else if (docUrls.isNotEmpty()) {
            log?.info("Discovery", "Aucun doc de découverte fetché (${docUrls.size} URL(s)) — état précédent conservé, cache persistant en repli")
        }
        activeApiVersions
    }

    /**
     * Annuaire configuré : `GET {annuaire}?name={api}&preferred=false`
     * (`preferred=false` retourne TOUTES les versions actives, pas
     * seulement la préférée) — collecte les `discoveryRestUrl` des
     * `items[]` portant le nom configuré. L'annuaire ne publie pas
     * toujours l'API (cas actuel) : liste vide alors, les documents
     * configurés prennent le relais. L'étape annuaire n'est jamais
     * sautée : si l'API y est publiée un jour, elle est ramassée ici.
     */
    private fun fetchDirectoryDocUrls(): List<String> {
        if (discoveryDirectoryUrl.isBlank() || discoveryApiName.isBlank()) return emptyList()
        val url = "$discoveryDirectoryUrl?name=${URLEncoder.encode(discoveryApiName, "UTF-8")}&preferred=false"
        val body = runCatching {
            probeClient.newCall(Request.Builder().url(url).build()).execute().use {
                if (it.isSuccessful) it.body?.string() else null
            }
        }.getOrNull()
        if (body == null) {
            log?.info("Discovery", "Annuaire de découverte inaccessible : $url")
            return emptyList()
        }
        return runCatching {
            json.parseToJsonElement(body).jsonObject["items"]?.jsonArray.orEmpty().mapNotNull { el ->
                val o = el.jsonObject
                if (o["name"]?.jsonPrimitive?.content == discoveryApiName) {
                    o["discoveryRestUrl"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                } else null
            }
        }.getOrDefault(emptyList())
    }

    /** Un document de découverte brut (`$discovery/rest?version=…`). */
    private fun fetchDiscoveryDoc(url: String): String? = runCatching {
        probeClient.newCall(Request.Builder().url(url).build()).execute().use {
            if (it.isSuccessful) it.body?.string() else null
        }
    }.getOrNull()

    /**
     * Parse un document de découverte : `version`, `baseUrl`,
     * `servicePath` et les méthodes exposées (`resources.models.methods`,
     * noms → chemins). La ressource `decisions` (méthode `create`) est
     * lue si un jour publiée — aujourd'hui l'endpoint de décision vient
     * de la config (`decisionsEndpointPath`), pas du document.
     */
    private fun parseDiscoveryDoc(body: String, sourceUrl: String): ApiVersionDoc? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val version = root["version"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return null
        val baseUrl = root["baseUrl"]?.jsonPrimitive?.content.orEmpty()
        val servicePath = root["servicePath"]?.jsonPrimitive?.content.orEmpty()
        val methods = mutableMapOf<String, String>()
        root["resources"]?.jsonObject?.get("models")?.jsonObject?.get("methods")?.jsonObject?.forEach { (name, el) ->
            val m = el.jsonObject
            val path = m["path"]?.jsonPrimitive?.contentOrNull
                ?: m["flatPath"]?.jsonPrimitive?.contentOrNull
            if (!path.isNullOrBlank()) methods[name] = path
        }
        root["resources"]?.jsonObject?.get("decisions")?.jsonObject?.get("methods")?.jsonObject
            ?.get("create")?.jsonObject?.let { m ->
                val path = m["path"]?.jsonPrimitive?.contentOrNull
                    ?: m["flatPath"]?.jsonPrimitive?.contentOrNull
                if (!path.isNullOrBlank()) methods["createDecision"] = path
            }
        // `systemInstruction` : lu dans le schéma de la requête du doc,
        // jamais deviné depuis le nom de version. Absent du schéma =
        // on suppose le champ supporté (c'est le cas publié).
        val supportsSystemInstruction = root["schemas"]?.jsonObject
            ?.get("GenerateContentRequest")?.jsonObject
            ?.get("properties")?.jsonObject
            ?.containsKey("systemInstruction") ?: true
        ApiVersionDoc(version, sourceUrl, baseUrl, servicePath, methods, supportsSystemInstruction)
    }.getOrNull()

    /** Chemin de méthode du doc pour une version, "" si inconnu. */
    fun methodPathFor(ver: String, method: String): String =
        docByVersion[ver]?.methods?.get(method).orEmpty()

    /** Vrai si le doc de la version déclare `systemInstruction` (défaut vrai si doc inconnu). */
    fun supportsSystemInstruction(ver: String): Boolean =
        docByVersion[ver]?.supportsSystemInstruction ?: true

    /**
     * URL complète d'une méthode modèle : `baseUrl` du doc + chemin,
     * `{+model}` / `{model}` substitué par `models/<id>`. "" si la
     * version ou la méthode est inconnue (appelant : abandonner).
     */
    fun modelMethodUrl(ver: String, method: String, modelId: String): String {
        val doc = docByVersion[ver] ?: return ""
        val template = doc.methods[method] ?: return ""
        val base = doc.baseUrl.trimEnd('/')
        if (base.isBlank()) return ""
        val path = template
            .replace("{+model}", "models/$modelId")
            .replace("{model}", modelId)
            .trimStart('/')
        return "$base/$path"
    }

    /** `baseUrl` du doc pour une version, "" si inconnue. */
    fun apiBaseUrl(ver: String): String = docByVersion[ver]?.baseUrl.orEmpty()

    /** Hôte extrait du `baseUrl` du doc, "" si inconnu (WebSocket Live). */
    fun wsHostFor(ver: String): String {
        val base = apiBaseUrl(ver)
        if (base.isBlank()) return ""
        val afterScheme = base.substringAfter("://", "")
        if (afterScheme.isBlank() || afterScheme == base) return ""
        return afterScheme.substringBefore('/').substringBefore(':').trim()
    }

    /**
     * URL de l'endpoint de décision structurée officiel (Beta) :
     * chemin `create` de la ressource `decisions` du doc s'il est
     * publié un jour, sinon `baseUrl` du doc + chemin configuré
     * (`decisionsEndpointPath`, référence officielle, modèle dans le
     * corps). Aucun chemin `decisions:createDecision` n'est jamais
     * fabriqué. "" si la version est inconnue ou aucun chemin.
     */
    fun decisionUrlFor(ver: String): String {
        val base = apiBaseUrl(ver).trimEnd('/')
        if (base.isBlank()) {
            log?.error("Discovery", "decisionUrlFor vide : version demandée=$ver, versions connues=${docByVersion.keys.sorted()}, baseUrl absente")
            return ""
        }
        val docPath = docByVersion[ver]?.methods?.get("createDecision")?.trim()?.trimStart('/')
            ?.takeIf { it.isNotBlank() && '{' !in it }
        val path = docPath ?: decisionsEndpointPath.trim().trimStart('/')
        if (path.isBlank()) {
            log?.error("Discovery", "decisionUrlFor vide : version demandée=$ver, aucun chemin (ni doc ni config)")
            return ""
        }
        return "$base/$path"
    }

    /**
     * Sonde de version pour l'endpoint décisions (test live) : la
     * version dont la liste de modèles expose le modèle décisionnel —
     * d'abord l'`orchestratorModelId` configuré, sinon n'importe quel
     * modèle classé DECISION via `supportedGenerationMethods`. "" si
     * aucun modèle décisionnel n'est connu : l'appelant utilise alors
     * la version du modèle choisi, le chemin config restant le repli.
     */
    fun decisionVersion(): String {
        val known = lastDiscoveredModels
        if (orchestratorModelId.isNotBlank()) {
            known.firstOrNull { it.id.equals(orchestratorModelId, ignoreCase = true) }?.let { return it.apiVersion }
        }
        return known.firstOrNull { it.nature == ModelNature.DECISION }?.apiVersion.orEmpty()
    }

    /** URL décisions via la sonde de version, sinon première version active. "" si aucune version connue. */
    fun decisionUrl(): String {
        val ver = decisionVersion().ifBlank { activeApiVersions.firstOrNull().orEmpty() }
        return if (ver.isBlank()) "" else decisionUrlFor(ver)
    }

    private fun persistedCacheFile(): File {
        val dir = storageGuard?.memoireDir ?: File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "LayaOmni/Memoire").apply { mkdirs() }
        return File(dir, "discovered_models.json")
    }

    /** Lit le cache persistant (docs + modèles) ; null si absent/illisible. */
    private fun loadPersistedCache(): DiscoveredModelsCache? = runCatching {
        val f = persistedCacheFile()
        if (!f.exists()) return null
        json.decodeFromString<DiscoveredModelsCache>(f.readText(Charsets.UTF_8))
    }.getOrNull()?.also { cache ->
        if (cache.versions.isNotEmpty()) {
            docByVersion = cache.versions.associateBy { it.version }
            if (activeApiVersions.isEmpty()) activeApiVersions = cache.versions.map { it.version }
            // Restauration réussie = état valide : le TTL de 15 min
            // s'applique dès lors, sinon chaque décision retenterait
            // le fetch live et risquerait de réintroduire un état partiel.
            lastVersionScanMs = System.currentTimeMillis()
        }
    }

    /** Persiste docs + modèles découverts (source hors-ligne). */
    private fun persistCache(models: List<DiscoveredModel>) {
        runCatching {
            val cache = DiscoveredModelsCache(
                updatedAtMs = System.currentTimeMillis(),
                versions = activeApiVersions.mapNotNull { docByVersion[it] },
                models = models
            )
            val f = persistedCacheFile()
            f.parentFile?.mkdirs()
            f.writeText(json.encodeToString(cache), Charsets.UTF_8)
        }
    }

    /**
     * Nature d'un modèle, décidée par les méthodes exposées dans
     * `models.list` (données de l'API) — jamais par le nom de la version.
     * DECISION si et seulement si `createDecision` est listée, ou si le
     * modèle est l'orchestrateur choisi par l'utilisateur.
     * TTS_AUDIO / MUSIC_AUDIO : l'API n'expose aucun drapeau méthode pour
     * l'audio parlé ou musical ; la classification s'appuie alors sur les
     * métadonnées de capacité publiées par l'API (description / id du
     * modèle) — pas sur une détection d'intention dans la demande.
     */
    private fun classifyNature(id: String, desc: String, methods: List<String>): ModelNature {
        if (orchestratorModelId.isNotBlank() && id.equals(orchestratorModelId, ignoreCase = true)) {
            return ModelNature.DECISION
        }
        val low = "$id $desc".lowercase()
        return when {
            "createDecision" in methods -> ModelNature.DECISION
            "embedContent" in methods && "generateContent" !in methods -> ModelNature.EMBEDDING
            "bidiGenerateContent" in methods && "generateContent" !in methods -> ModelNature.LIVE_BIDI
            "predictLongRunning" in methods -> ModelNature.VIDEO_GEN
            "generateImages" in methods || "-image" in id.lowercase() || "imagen" in id.lowercase() || "nano-banana" in id.lowercase() -> ModelNature.IMAGE_GEN
            "-tts" in id.lowercase() || "text-to-speech" in low -> ModelNature.TTS_AUDIO
            "lyria" in id.lowercase() -> ModelNature.MUSIC_AUDIO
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

    /**
     * Liste tous les modèles via le chemin `list` de chaque document de
     * découverte (`baseUrl` + chemin, `pageSize=50`, suivi de
     * `nextPageToken` jusqu'à épuisement — arrêt sur token vide ou
     * répété, plafond `discoveryMaxPages` de la config). Le résultat est
     * persisté dans `Memoire/discovered_models.json`. Hors-ligne (aucune
     * version documentée ou listage en échec), seuls les modèles du
     * cache persistant sont lus ; sans cache : liste vide, aucun seed.
     * Quotas initiaux : illimités — ils sont APPRIS dynamiquement dès
     * qu'un HTTP 429 renvoie QuotaFailure / RetryInfo (routeur).
     */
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
        val discovered = if (versionsToScan.isEmpty()) {
            loadPersistedCache()?.models.orEmpty()
        } else {
            val listed = listModelsForVersions(apiKey, versionsToScan)
            if (listed.isEmpty()) loadPersistedCache()?.models.orEmpty() else listed
        }
        if (discovered.isNotEmpty()) {
            cacheByKey[apiKey] = now to discovered
            lastDiscoveredModels = discovered
        }
        discovered
    }

    /** Liste les modèles de chaque version documentée, page par page. */
    private suspend fun listModelsForVersions(apiKey: String, versions: List<String>): List<DiscoveredModel> =
        withContext(Dispatchers.IO) {
            val byId = linkedMapOf<String, DiscoveredModel>()
            val foundLive = linkedSetOf<String>()
            for (ver in versions) {
                val baseListUrl = modelMethodUrl(ver, "list", "")
                if (baseListUrl.isBlank()) {
                    log?.info("Discovery", "Listage $ver ignoré : pas de chemin `list` dans le doc")
                    continue
                }
                var pageToken: String? = null
                var pages = 0
                val seenTokens = mutableSetOf<String>()
                val modelsBefore = byId.size
                while (true) {
                    if (discoveryMaxPages > 0 && pages >= discoveryMaxPages) break
                    val url = buildString {
                        append(baseListUrl)
                        append(if ('?' in baseListUrl) "&" else "?")
                        // pageSize=50 : le serveur pagine par 50 ; les modèles
                        // de décision / preview / live sont souvent pages 2-3.
                        append("pageSize=50")
                        if (!pageToken.isNullOrBlank()) {
                            append("&pageToken=")
                            append(URLEncoder.encode(pageToken, "UTF-8"))
                        }
                    }
                    // Un échec de page ne doit pas amputer le listage en
                    // silence : un seul nouvel essai, puis abandon de la
                    // version (les pages déjà lues sont gardées).
                    var body: String? = null
                    var attempts = 0
                    while (body == null && attempts < 2) {
                        attempts++
                        body = runCatching {
                            http.newCall(
                                Request.Builder().url(url).addHeader("x-goog-api-key", apiKey.trim()).build()
                            ).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
                        }.getOrNull()
                    }
                    if (body == null) {
                        log?.info("Discovery", "Listage $ver : page ${pages + 1} inaccessible après $attempts essai(s) — abandon de la version ($pages page(s) lue(s))")
                        break
                    }
                    pages++
                    val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                    if (root == null) {
                        log?.info("Discovery", "Listage $ver : page $pages illisible — abandon de la version")
                        break
                    }
                    parseModelsPage(root, ver, byId, foundLive)
                    val next = root["nextPageToken"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    if (next == null || next in seenTokens) break
                    seenTokens += next
                    pageToken = next
                }
                log?.info("Discovery", "Listage $ver : ${byId.size - modelsBefore} modèle(s), $pages page(s)")
            }
            if (foundLive.isNotEmpty()) liveAudioModels = foundLive.toList()
            val discovered = byId.values.toList()
            if (discovered.isNotEmpty()) persistCache(discovered)
            discovered
        }

    /** Parse une page `models.list` ; premier document gagne (ordre config). */
    private fun parseModelsPage(
        root: JsonObject,
        ver: String,
        byId: MutableMap<String, DiscoveredModel>,
        foundLive: MutableSet<String>
    ) {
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
            if (id !in byId) {
                byId[id] = DiscoveredModel(
                    id = id,
                    displayName = disp.ifBlank { id },
                    provider = ProviderKind.GEMINI,
                    apiVersion = ver,
                    inputLimit = inTok,
                    outputLimit = outTok.coerceAtMost(65_536),
                    rpmLimit = Int.MAX_VALUE,
                    tpmLimit = Int.MAX_VALUE,
                    rpdLimit = Int.MAX_VALUE,
                    minGapMs = 0L,
                    dynamicScore = 0.0,
                    nature = nature,
                    supportsThinking = thinking,
                    supportedMethods = methods
                )
            }
        }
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
                            ModelNature.IMAGE_GEN -> modelMethodUrl(spec.apiVersion, "generateContent", spec.id) to payloadImg
                            ModelNature.TTS_AUDIO -> modelMethodUrl(spec.apiVersion, "generateContent", spec.id) to payloadTts
                            else -> modelMethodUrl(spec.apiVersion, "generateContent", spec.id) to payloadText
                        }
                        if (url.isBlank()) return@async Triple(spec, keyNum, "—")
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
            m.copy(dynamicScore = markov + tier + verNum + latestBonus + previewPen)
        }.sortedByDescending { it.dynamicScore }
    }
}
