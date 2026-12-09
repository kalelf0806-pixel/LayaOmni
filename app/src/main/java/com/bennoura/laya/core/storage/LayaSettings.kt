package com.bennoura.laya.core.storage

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * ÉTAPES 2-3, CORRECTIF DÉMARRAGE — Paramètres NON secrets, externalisés.
 *
 * Source unique des valeurs par défaut : `assets/laya/config/defaults.json`.
 * Au premier lancement (quand le stockage est prêt), ces valeurs sont
 * copiées dans `LayaOmni/System/laya_settings.json` (espace Système,
 * modifiable à chaud : il suffit d'éditer le JSON, il est relu au prochain
 * accès — la date/taille du fichier invalide le cache).
 *
 * AUCUN secret ne transite jamais par ce fichier : les clés API / tokens
 * vivent exclusivement dans [com.bennoura.laya.core.security.SecretVault]
 * (AndroidKeystore, AES-GCM).
 *
 * CORRECTIF DÉMARRAGE : plus de `@Serializable` / `kotlinx.serialization`
 * ici. Le parsing/écriture utilise `org.json.JSONObject`, natif Android :
 * aucune `SerializationException` possible au démarrage, aucune dépendance
 * au plugin de sérialisation pour les paramètres. Un JSON invalide (édition
 * manuelle en cours) n'est jamais écrasé : les valeurs en cache ou celles
 * de l'asset sont servies en repli.
 *
 * ZÉRO `Android/data/` : tant que `MANAGE_EXTERNAL_STORAGE` n'est pas
 * accordée, rien n'est écrit — les paramètres vivent uniquement en RAM
 * ([memorySettings], initialisés depuis l'asset). Dès que la permission
 * est accordée, le contenu RAM est persisté dans `Download/LayaOmni/`.
 */
data class LayaSettings(
    val groqBaseUrl: String = "",
    val openRouterBaseUrl: String = "",
    val agnesBaseUrl: String = "",
    val agnesVideoModel: String = "",
    val imageEnginesOrder: List<String> = emptyList(),
    val gemmaModelPath: String = "",
    val medicalDbPath: String = "",
    val pinnedSkillIds: Set<String> = emptySet(),
    val orchestratorModelId: String = "",
    val ttsVoiceName: String = "",
    /** Clé anonyme PUBLIQUE d'AI Horde (documentée comme telle par le service),
     *  utilisée uniquement quand aucune clé personnelle n'est dans le coffre. */
    val hordeAnonymousKey: String = "",
    val execMode: String = "CLOUD_AUTO",
    val themeMode: String = "SYSTEM",
    val memoryEnabled: Boolean = false,
    val llmBackend: String = "GPU",
    val llmMaxTokens: Int = 2048,
    val llmMaxPromptChars: Int = 4096,
    val llmTemperature: Float = 0.2f,
    val llmTopK: Int = 40,
    val llmTopP: Float = 0.95f,
    val llmAutoUnloadSec: Int = 60,
    // Bornes de validation — elles aussi définies dans defaults.json.
    val llmMinTokens: Int = 512,
    val llmMaxTokensLimit: Int = 4096,
    val llmMinPromptChars: Int = 2048,
    val llmMaxPromptCharsLimit: Int = 16384,
    val llmMaxTemperature: Float = 1.2f,
    val llmMaxTopK: Int = 80,
    val llmMinTopP: Float = 0.5f,
    val llmMinUnloadSec: Int = 15,
    val llmMaxUnloadSec: Int = 600,
    // Étape 3 — anti-SSRF : domaines autorisés pour les workflows dynamiques.
    val allowedSkillHosts: List<String> = emptyList(),
    val allowHttpForSkills: Boolean = false,
    val allowPrivateNetworkForSkills: Boolean = false,
    // Étape 5 — correspondance SoC -> dossier de binaires NPU (QNN).
    // Table de compatibilité des binaires, pas un palier de capacité.
    val npuSocFolders: Map<String, String> = emptyMap(),
    // Style visuel : suffixes de prompt par style décidé en Passe 1
    // (clés = noms de VisualStyle). Externalisé : aucun fragment de
    // prompt anglais en dur dans le routeur d'images.
    val imageStyleSuffixes: Map<String, String> = emptyMap(),
    // Découverte des modèles à la source (zéro version/serveur deviné) :
    // l'annuaire et les documents de découverte Google sont lus depuis
    // la config, jamais codés en dur dans le Kotlin. Valeurs vides =
    // source non configurée (le routeur n'utilise alors que le cache).
    val discoveryDirectoryUrl: String = "",
    val discoveryApiName: String = "",
    val discoveryDocUrls: List<String> = emptyList(),
    val discoveryMaxPages: Int = 0,
    // Chemin de l'endpoint de décision structurée officiel (Beta) :
    // baseUrl du doc + ce chemin (chemin configuré, jamais en dur).
    val decisionsEndpointPath: String = "",
    // Chemin du service Live bidirectionnel (`{version}` substitué à
    // l'exécution) : hôte via la découverte, chemin via la config.
    val liveBidiServicePath: String = ""
)

class LayaSettingsStore(context: Context, private val storageGuard: StorageGuard) {
    private val appContext = context.applicationContext

    companion object {
        /** Chemin de l'asset qui porte les valeurs par défaut. */
        const val ASSET_DEFAULTS_PATH = "laya/config/defaults.json"
    }

    private val lock = Any()

    @Volatile private var cached: LayaSettings? = null
    @Volatile private var cachedModified: Long = -1L
    @Volatile private var cachedSize: Long = -1L

    /** Paramètres gardés uniquement en RAM tant que le stockage n'est pas prêt. */
    @Volatile private var memorySettings: LayaSettings? = null

    /** Vrai si les paramètres en RAM ont été modifiés par l'utilisateur
     *  (et doivent être persistés quand le stockage devient prêt) —
     *  faux quand la RAM ne contient que les défauts de l'asset. */
    @Volatile private var memoryDirty: Boolean = false

    // ------------------------------------------------------------------
    // Conversion org.json <-> LayaSettings (aucune sérialisation générée)
    // ------------------------------------------------------------------

    private fun fromJsonObject(obj: JSONObject): LayaSettings {
        fun str(key: String, fallback: String = ""): String =
            if (obj.has(key) && !obj.isNull(key)) obj.optString(key, fallback) else fallback
        fun intVal(key: String, fallback: Int): Int =
            if (obj.has(key) && !obj.isNull(key)) obj.optInt(key, fallback) else fallback
        fun floatVal(key: String, fallback: Float): Float =
            if (obj.has(key) && !obj.isNull(key)) obj.optDouble(key, fallback.toDouble()).toFloat() else fallback
        fun boolVal(key: String, fallback: Boolean): Boolean =
            if (obj.has(key) && !obj.isNull(key)) obj.optBoolean(key, fallback) else fallback
        fun strList(key: String): List<String> {
            val arr: JSONArray = obj.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i -> arr.optString(i, "").takeIf { it.isNotBlank() } }
        }
        fun strMap(key: String): Map<String, String> {
            val o: JSONObject = obj.optJSONObject(key) ?: return emptyMap()
            val out = mutableMapOf<String, String>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = o.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) out[k] = v
            }
            return out
        }
        val base = LayaSettings()
        return LayaSettings(
            groqBaseUrl = str("groqBaseUrl", base.groqBaseUrl),
            openRouterBaseUrl = str("openRouterBaseUrl", base.openRouterBaseUrl),
            agnesBaseUrl = str("agnesBaseUrl", base.agnesBaseUrl),
            agnesVideoModel = str("agnesVideoModel", base.agnesVideoModel),
            imageEnginesOrder = strList("imageEnginesOrder").ifEmpty { base.imageEnginesOrder },
            gemmaModelPath = str("gemmaModelPath", base.gemmaModelPath),
            medicalDbPath = str("medicalDbPath", base.medicalDbPath),
            pinnedSkillIds = strList("pinnedSkillIds").toSet().ifEmpty { base.pinnedSkillIds },
            orchestratorModelId = str("orchestratorModelId", base.orchestratorModelId),
            ttsVoiceName = str("ttsVoiceName", base.ttsVoiceName),
            hordeAnonymousKey = str("hordeAnonymousKey", base.hordeAnonymousKey),
            execMode = str("execMode", base.execMode),
            themeMode = str("themeMode", base.themeMode),
            memoryEnabled = boolVal("memoryEnabled", base.memoryEnabled),
            llmBackend = str("llmBackend", base.llmBackend),
            llmMaxTokens = intVal("llmMaxTokens", base.llmMaxTokens),
            llmMaxPromptChars = intVal("llmMaxPromptChars", base.llmMaxPromptChars),
            llmTemperature = floatVal("llmTemperature", base.llmTemperature),
            llmTopK = intVal("llmTopK", base.llmTopK),
            llmTopP = floatVal("llmTopP", base.llmTopP),
            llmAutoUnloadSec = intVal("llmAutoUnloadSec", base.llmAutoUnloadSec),
            llmMinTokens = intVal("llmMinTokens", base.llmMinTokens),
            llmMaxTokensLimit = intVal("llmMaxTokensLimit", base.llmMaxTokensLimit),
            llmMinPromptChars = intVal("llmMinPromptChars", base.llmMinPromptChars),
            llmMaxPromptCharsLimit = intVal("llmMaxPromptCharsLimit", base.llmMaxPromptCharsLimit),
            llmMaxTemperature = floatVal("llmMaxTemperature", base.llmMaxTemperature),
            llmMaxTopK = intVal("llmMaxTopK", base.llmMaxTopK),
            llmMinTopP = floatVal("llmMinTopP", base.llmMinTopP),
            llmMinUnloadSec = intVal("llmMinUnloadSec", base.llmMinUnloadSec),
            llmMaxUnloadSec = intVal("llmMaxUnloadSec", base.llmMaxUnloadSec),
            allowedSkillHosts = strList("allowedSkillHosts"),
            allowHttpForSkills = boolVal("allowHttpForSkills", base.allowHttpForSkills),
            allowPrivateNetworkForSkills = boolVal("allowPrivateNetworkForSkills", base.allowPrivateNetworkForSkills),
            npuSocFolders = strMap("npuSocFolders"),
            imageStyleSuffixes = strMap("imageStyleSuffixes"),
            discoveryDirectoryUrl = str("discoveryDirectoryUrl", base.discoveryDirectoryUrl),
            discoveryApiName = str("discoveryApiName", base.discoveryApiName),
            discoveryDocUrls = strList("discoveryDocUrls").ifEmpty { base.discoveryDocUrls },
            discoveryMaxPages = intVal("discoveryMaxPages", base.discoveryMaxPages),
            decisionsEndpointPath = str("decisionsEndpointPath", base.decisionsEndpointPath),
            liveBidiServicePath = str("liveBidiServicePath", base.liveBidiServicePath)
        )
    }

    private fun toJsonObject(s: LayaSettings): JSONObject = JSONObject().apply {
        put("groqBaseUrl", s.groqBaseUrl)
        put("openRouterBaseUrl", s.openRouterBaseUrl)
        put("agnesBaseUrl", s.agnesBaseUrl)
        put("agnesVideoModel", s.agnesVideoModel)
        put("imageEnginesOrder", JSONArray(s.imageEnginesOrder))
        put("gemmaModelPath", s.gemmaModelPath)
        put("medicalDbPath", s.medicalDbPath)
        put("pinnedSkillIds", JSONArray(s.pinnedSkillIds.toList()))
        put("orchestratorModelId", s.orchestratorModelId)
        put("ttsVoiceName", s.ttsVoiceName)
        put("hordeAnonymousKey", s.hordeAnonymousKey)
        put("execMode", s.execMode)
        put("themeMode", s.themeMode)
        put("memoryEnabled", s.memoryEnabled)
        put("llmBackend", s.llmBackend)
        put("llmMaxTokens", s.llmMaxTokens)
        put("llmMaxPromptChars", s.llmMaxPromptChars)
        put("llmTemperature", s.llmTemperature.toDouble())
        put("llmTopK", s.llmTopK)
        put("llmTopP", s.llmTopP.toDouble())
        put("llmAutoUnloadSec", s.llmAutoUnloadSec)
        put("llmMinTokens", s.llmMinTokens)
        put("llmMaxTokensLimit", s.llmMaxTokensLimit)
        put("llmMinPromptChars", s.llmMinPromptChars)
        put("llmMaxPromptCharsLimit", s.llmMaxPromptCharsLimit)
        put("llmMaxTemperature", s.llmMaxTemperature.toDouble())
        put("llmMaxTopK", s.llmMaxTopK)
        put("llmMinTopP", s.llmMinTopP.toDouble())
        put("llmMinUnloadSec", s.llmMinUnloadSec)
        put("llmMaxUnloadSec", s.llmMaxUnloadSec)
        put("allowedSkillHosts", JSONArray(s.allowedSkillHosts))
        put("allowHttpForSkills", s.allowHttpForSkills)
        put("allowPrivateNetworkForSkills", s.allowPrivateNetworkForSkills)
        put("npuSocFolders", JSONObject(s.npuSocFolders))
        put("imageStyleSuffixes", JSONObject(s.imageStyleSuffixes))
        put("discoveryDirectoryUrl", s.discoveryDirectoryUrl)
        put("discoveryApiName", s.discoveryApiName)
        put("discoveryDocUrls", JSONArray(s.discoveryDocUrls))
        put("discoveryMaxPages", s.discoveryMaxPages)
        put("decisionsEndpointPath", s.decisionsEndpointPath)
        put("liveBidiServicePath", s.liveBidiServicePath)
    }

    /** Valeurs par défaut lues depuis l'asset. Jamais de valeurs codées en dur ici. */
    fun assetDefaults(): LayaSettings = runCatching {
        appContext.assets.open(ASSET_DEFAULTS_PATH).bufferedReader(Charsets.UTF_8).use { reader ->
            fromJsonObject(JSONObject(reader.readText()))
        }
    }.getOrElse { LayaSettings() }

    fun settingsFile(): File = storageGuard.settingsJsonFile

    /** Relit le fichier à chaud si sa date ou sa taille a changé, sinon sert le cache. */
    fun load(): LayaSettings {
        // Mode RAM uniquement : aucune écriture tant que la permission n'est pas accordée.
        if (!storageGuard.isStorageReady) {
            val mem = memorySettings
            if (mem != null) return mem
            val seeded = assetDefaults()
            memorySettings = seeded
            return seeded
        }
        val file = settingsFile()
        synchronized(lock) {
            // Le stockage vient d'être autorisé et l'utilisateur avait
            // réglé des paramètres en RAM : on les persiste (sans jamais
            // écraser le fichier avec les seuls défauts de l'asset).
            if (memoryDirty && memorySettings != null) {
                val mem = memorySettings!!
                memorySettings = null
                memoryDirty = false
                saveInternal(mem, file)
                return mem
            }
            memorySettings = null
            val cachedValue = cached
            if (cachedValue != null && file.exists() &&
                file.lastModified() == cachedModified && file.length() == cachedSize
            ) return cachedValue
            if (!file.exists()) {
                val seeded = assetDefaults()
                saveInternal(seeded, file)
                return seeded
            }
            val parsed = runCatching {
                fromJsonObject(JSONObject(file.readText(Charsets.UTF_8)))
            }.getOrNull()
            // JSON invalide (édition manuelle en cours / corrompu) : on ne
            // l'écrase surtout pas, on sert le cache ou les défauts de l'asset.
            val result = parsed ?: cachedValue ?: memorySettings ?: assetDefaults()
            if (parsed != null) {
                cached = result
                cachedModified = file.lastModified()
                cachedSize = file.length()
            }
            return result
        }
    }

    fun save(settings: LayaSettings) {
        if (!storageGuard.isStorageReady) {
            memorySettings = settings
            memoryDirty = true
            return
        }
        synchronized(lock) { saveInternal(settings, settingsFile()) }
    }

    fun update(transform: (LayaSettings) -> LayaSettings): LayaSettings {
        val next = transform(load())
        save(next)
        return next
    }

    /** Force la relecture du fichier (édition manuelle à chaud). */
    fun reload(): LayaSettings {
        synchronized(lock) {
            cached = null
            cachedModified = -1L
            cachedSize = -1L
        }
        return load()
    }

    fun ensureSeeded() {
        runCatching { load() }
    }

    private fun saveInternal(settings: LayaSettings, file: File) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(toJsonObject(settings).toString(2), Charsets.UTF_8)
            if (file.exists()) file.delete()
            tmp.renameTo(file)
            cached = settings
            cachedModified = file.lastModified()
            cachedSize = file.length()
        }
    }
}
