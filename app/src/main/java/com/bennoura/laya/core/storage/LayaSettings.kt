package com.bennoura.laya.core.storage

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * ÉTAPE 2 — Paramètres NON secrets, externalisés.
 *
 * Source unique des valeurs par défaut : `assets/laya/config/defaults.json`.
 * Au premier lancement, ces valeurs sont copiées dans
 * `LayaOmni/System/laya_settings.json` (espace Système, modifiable à chaud
 * par l'utilisateur : il suffit d'éditer le JSON, il est relu au prochain
 * accès — la date/taille du fichier invalide le cache).
 *
 * AUCUN secret ne transite jamais par ce fichier : les clés API / tokens
 * vivent exclusivement dans [com.bennoura.laya.core.security.SecretVault]
 * (AndroidKeystore, AES-GCM). Ce fichier ne contient que des URL publiques,
 * des chemins, des noms de modèles et des hyperparamètres.
 */
@Serializable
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
    val llmMaxUnloadSec: Int = 600
)

class LayaSettingsStore(context: Context, private val storageGuard: StorageGuard) {
    private val appContext = context.applicationContext
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
        coerceInputValues = true
    }

    companion object {
        /** Chemin de l'asset qui porte les valeurs par défaut. */
        const val ASSET_DEFAULTS_PATH = "laya/config/defaults.json"
    }

    private val lock = Any()

    @Volatile private var cached: LayaSettings? = null
    @Volatile private var cachedModified: Long = -1L
    @Volatile private var cachedSize: Long = -1L

    /** Valeurs par défaut lues depuis l'asset. Jamais de valeurs codées en dur ici. */
    fun assetDefaults(): LayaSettings = runCatching {
        appContext.assets.open(ASSET_DEFAULTS_PATH).bufferedReader(Charsets.UTF_8).use { reader ->
            json.decodeFromString<LayaSettings>(reader.readText())
        }
    }.getOrElse { LayaSettings() }

    fun settingsFile(): File = storageGuard.settingsJsonFile

    /** Relit le fichier à chaud si sa date ou sa taille a changé, sinon sert le cache. */
    fun load(): LayaSettings {
        val file = settingsFile()
        synchronized(lock) {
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
                json.decodeFromString<LayaSettings>(file.readText(Charsets.UTF_8))
            }.getOrNull()
            // JSON invalide (édition manuelle en cours / corrompu) : on ne
            // l'écrase surtout pas, on sert le cache ou les défauts de l'asset.
            val result = parsed ?: cachedValue ?: assetDefaults()
            if (parsed != null) {
                cached = result
                cachedModified = file.lastModified()
                cachedSize = file.length()
            }
            return result
        }
    }

    fun save(settings: LayaSettings) {
        synchronized(lock) { saveInternal(settings, settingsFile()) }
    }

    fun update(transform: (LayaSettings) -> LayaSettings): LayaSettings {
        synchronized(lock) {
            val next = transform(load())
            saveInternal(next, settingsFile())
            return next
        }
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
        load()
    }

    private fun saveInternal(settings: LayaSettings, file: File) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(settings), Charsets.UTF_8)
            if (file.exists()) file.delete()
            tmp.renameTo(file)
            cached = settings
            cachedModified = file.lastModified()
            cachedSize = file.length()
        }
    }
}
