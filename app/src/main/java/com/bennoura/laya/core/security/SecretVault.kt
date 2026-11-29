package com.bennoura.laya.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecretVault(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("laya_vault_enc", Context.MODE_PRIVATE)
    private val alias = "LayaMasterKey_AES256"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    fun putSecret(key: String, value: String) {
        if (value.isBlank()) {
            prefs.edit().remove(key).apply()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        }
        val encrypted = cipher.doFinal(value.trim().toByteArray(Charsets.UTF_8))
        val payload = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        prefs.edit().putString(key, payload).apply()
    }

    fun getSecret(key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        val parts = raw.split(":", limit = 2)
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            }
            String(cipher.doFinal(data), Charsets.UTF_8)
        }.getOrNull()
    }

    fun getGeminiApiKey(): String? = getSecret("gemini_api_key")
    fun setGeminiApiKey(v: String) = putSecret("gemini_api_key", v)
    fun getOpenAlexKey(): String? = getSecret("openalex_api_key")
    fun setOpenAlexKey(v: String) = putSecret("openalex_api_key", v)
    fun getFtClientId(): String? = getSecret("ft_client_id")
    fun getFtClientSecret(): String? = getSecret("ft_client_secret")
    fun getOutlookEmail(): String = getSecret("outlook_email") ?: "ali.bennoura@hotmail.fr"
    fun setOutlookEmail(v: String) = putSecret("outlook_email", v)
    fun getOutlookRefreshToken(): String? = getSecret("outlook_refresh_token")
    fun setOutlookRefreshToken(v: String) = putSecret("outlook_refresh_token", v)
    fun getOpenAiBaseUrl(): String? = getSecret("openai_compat_url")
    fun getOpenAiApiKey(): String? = getSecret("openai_compat_key")

    fun getLocalModelPath(): String = prefs.getString("gemma_model_path", DEFAULT_GEMMA_PATH) ?: DEFAULT_GEMMA_PATH
    fun setLocalModelPath(path: String) = prefs.edit().putString("gemma_model_path", path.trim()).apply()
    fun getMedicalDbPath(): String = prefs.getString("medical_db_path", DEFAULT_MEDICAL_DB) ?: DEFAULT_MEDICAL_DB
    fun setMedicalDbPath(path: String) = prefs.edit().putString("medical_db_path", path.trim()).apply()
    fun getObsidianDbPath(): String = prefs.getString("obsidian_db_path", DEFAULT_OBSIDIAN_DB) ?: DEFAULT_OBSIDIAN_DB
    fun setObsidianDbPath(path: String) = prefs.edit().putString("obsidian_db_path", path.trim()).apply()

    companion object {
        const val DEFAULT_GEMMA_PATH = "/storage/emulated/0/Download/IA_Pirate/models/Google/Gemma-4/litertlm/gemma-4-E4B-it-gpu.litertlm"
        const val DEFAULT_MEDICAL_DB = "/storage/emulated/0/Download/medical_fts.db"
        const val DEFAULT_OBSIDIAN_DB = "/storage/emulated/0/Download/ObsidianVault/MonObsidian/.brain_memory.db"
    }
}
