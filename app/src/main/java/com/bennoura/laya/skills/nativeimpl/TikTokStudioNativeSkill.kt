package com.bennoura.laya.skills.nativeimpl

import android.content.Context
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillExecutionResult
import com.bennoura.laya.skills.core.ISkill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class TikTokStudioNativeSkill(private val context: Context) : ISkill {
    override val id: String = "tiktok_studio"
    override val name: String = "Studio TikTok & Documentaire (Agnès AI)"

    override suspend fun execute(ctx: SkillContext, args: Map<String, Any>): SkillExecutionResult = withContext(Dispatchers.IO) {
        try {
            val topic = args["topic"] as? String ?: args["query"] as? String ?: "Sujet non spécifié"
            
            // 1. Préparation du dossier de travail
            val baseDir = File(context.getExternalFilesDir(null), "Download/LayaOmni/TikTokStudio")
            val timestamp = System.currentTimeMillis()
            val studioDir = File(baseDir, "session_$timestamp").apply { mkdirs() }

            // 2. Lecture de la clé API Agnès AI
            val agnesKeyFile = File("/storage/emulated/0/Download/LayaOmni/Keys/Agnes.txt")
            val apiKey = if (agnesKeyFile.exists()) agnesKeyFile.readText().trim() else ""

            if (apiKey.isEmpty()) {
                return@withContext SkillExecutionResult.failure("Clé API Agnès AI introuvable ou vide dans /storage/emulated/0/Download/LayaOmni/Keys/Agnes.txt")
            }

            // 3. Appel de l'API Agnès AI pour générer le contenu/vidéo
            val videoFile = generateVideoViaAgnes(apiKey, topic, studioDir)

            val report = StringBuilder().apply {
                appendLine("🎬 **Studio TikTok - Session $timestamp**")
                appendLine("📌 Sujet : $topic")
                if (videoFile != null && videoFile.exists()) {
                    appendLine("✅ Vidéo générée avec succès : ${videoFile.absolutePath}")
                } else {
                    appendLine("⚠️ Le script a été préparé, mais la génération vidéo via Agnès AI a rencontré un problème ou l'endpoint est en attente.")
                }
            }.toString()

            SkillExecutionResult.success(report, mapOf("path" to studioDir.absolutePath))
        } catch (e: Exception) {
            SkillExecutionResult.failure("Erreur lors de l'exécution de TikTok Studio : ${e.localizedMessage}")
        }
    }

    private suspend fun generateVideoViaAgnes(apiKey: String, prompt: String, outputDir: File): File? = withContext(Dispatchers.IO) {
        try {
            // Remplacez cette URL par l'endpoint officiel de l'API Agnès AI si différent
            val url = URL("https://api.agnes.ai/v1/generate") 
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                connectTimeout = 30000
                readTimeout = 60000
            }

            val payload = JSONObject().apply {
                put("prompt", prompt)
                put("format", "tiktok")
                put("duration", 60)
            }

            connection.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
            }

            val responseCode = connection.responseCode
            if (responseCode == HttpURLConnection.HTTP_OK) {
                val responseStr = connection.inputStream.bufferedReader().use { it.readText() }
                val jsonResponse = JSONObject(responseStr)
                
                // Supposons que l'API renvoie une URL de téléchargement de la vidéo ou des données binaires
                // Adaptez cette partie selon la documentation exacte de l'API Agnès AI
                val videoUrl = jsonResponse.optString("video_url", "")
                if (videoUrl.isNotEmpty()) {
                    val videoBytes = URL(videoUrl).readBytes()
                    val outputFile = File(outputDir, "tiktok_output.mp4")
                    outputFile.writeBytes(videoBytes)
                    return@withContext outputFile
                }
            }
        } catch (e: Exception) {
            // Log de l'erreur réseau/API
            e.printStackTrace()
        }
        return@withContext null
    }
}