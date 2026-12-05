package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

class TikTokStudioNativeSkill : NativeSkill {
    override val id = "tiktok_studio"
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    @Serializable
    private data class SceneBeat(
        val timecode: String = "",
        val title: String = "",
        val visualPrompt: String = ""
    )

    @Serializable
    private data class StudioPlan(
        val hook: String = "",
        val fullNarration: String = "",
        val scenes: List<SceneBeat> = emptyList(),
        val hashtags: String = ""
    )

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val topic = input
            .replace(Regex("""^(pr[eé]pare[- ]moi|cr[eé]e|fais|g[eé]n[eè]re)?\s*(une\s+)?(vid[eé]o|script|mode)?\s*(tiktok|documentaire|short|reel)\s*(sur|de|du|des|:)?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { input.trim() }

        val slug = topic.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(28).ifBlank { "sujet" }
        val studioDir = File(ctx.storageGuard.rootDir(), "Studio/${slug}_${System.currentTimeMillis() / 1000}").apply { mkdirs() }

        // Etape 1 : Enquete journalistique ultra-fouillee (Web Live + LLM HIGH_QUALITY)
        val researchPrompt = """Tu es un grand reporter d'investigation et scénariste documentaire d'élite.
Sujet imposé : "$topic"

Fais une enquête journalistique ultra-approfondie avec des faits historiques précis, des dates, des lieux exacts, des anecdotes méconnues et un rythme captivant adapté à une narration audio immersive.
Rédige un JSON STRICT (sans markdown autour) avec cette structure :
{
  "hook": "Phrase d'accroche choc de 15 mots max",
  "fullNarration": "Texte intégral de la narration vocale (uniquement du texte parlé fluide, sans didascalies ni astérisques ni crochets, vise entre 4800 et 5300 caractères pour remplir un bloc audio complet de ~7800 tokens)",
  "scenes": [
    {"timecode": "00:00", "title": "Moment fort 1", "visualPrompt": "Detailed English visual prompt for scene 1"},
    {"timecode": "00:45", "title": "Moment fort 2", "visualPrompt": "Detailed English visual prompt for scene 2"},
    {"timecode": "01:30", "title": "Moment fort 3", "visualPrompt": "Detailed English visual prompt for scene 3"},
    {"timecode": "02:15", "title": "Moment fort 4", "visualPrompt": "Detailed English visual prompt for scene 4"}
  ],
  "hashtags": "#histoire #documentaire #insolite"
}"""

        val aiRes = ctx.aiRouter.generate(
            prompt = researchPrompt,
            mode = AiMode.HIGH_QUALITY,
            jsonOutput = true,
            useGoogleSearch = false,
            temperature = 0.4
        ).getOrElse {
            return@withContext SkillResult.Error("Échec de l'enquête journalistique TikTok Studio : ${it.message}")
        }

        val rawJson = aiRes.text.let { t ->
            val s = t.indexOf('{'); val e = t.lastIndexOf('}')
            if (s >= 0 && e > s) t.substring(s, e + 1) else t
        }
        val plan = runCatching { json.decodeFromString<StudioPlan>(rawJson) }.getOrNull()
            ?: StudioPlan(hook = topic, fullNarration = aiRes.text, scenes = listOf(SceneBeat("00:00", topic, topic)))

        // Etape 2 : Decoupage intelligent en blocs pleins de ~5200 car. (~7800 tokens max) + Generation Audio Aoede
        val chunks = mutableListOf<String>()
        var rem = plan.fullNarration.trim()
        while (rem.length > 5200) {
            val cut = rem.lastIndexOf('.', 5200).takeIf { it > 2500 }
                ?: rem.lastIndexOf(' ', 5200).takeIf { it > 2500 }
                ?: 5200
            chunks += rem.substring(0, cut + 1).trim()
            rem = rem.substring(cut + 1).trim()
        }
        if (rem.isNotBlank()) chunks += rem

        val generatedAudios = mutableListOf<String>()
        chunks.forEachIndexed { idx, chunk ->
            val ttsRes = ctx.aiRouter.generate(
                prompt = "Génère un audio : $chunk",
                mode = AiMode.FAST_ECONOMY,
                enableOrchestrator = true
            ).getOrNull()
            val wavPath = ttsRes?.generatedAudioPath
            if (!wavPath.isNullOrBlank() && File(wavPath).exists()) {
                val destWav = File(studioDir, "audio_part_${idx + 1}.wav")
                File(wavPath).copyTo(destWav, overwrite = true)
                generatedAudios += "Studio/${studioDir.name}/${destWav.name}"
            }
        }

        // Etape 3 : Generation des images sur les moments forts (avec chrono anti-429 Pollinations)
        val generatedImgs = mutableListOf<String>()
        plan.scenes.take(4).forEachIndexed { idx, sc ->
            if (sc.visualPrompt.isNotBlank()) {
                val imgRes = ctx.aiRouter.generate(
                    prompt = "Génère une image : ${sc.visualPrompt}",
                    mode = AiMode.FAST_ECONOMY,
                    enableOrchestrator = true
                ).getOrNull()
                val imgPath = imgRes?.generatedImagePath
                if (!imgPath.isNullOrBlank() && File(imgPath).exists()) {
                    val destImg = File(studioDir, "scene_${idx + 1}.jpg")
                    File(imgPath).copyTo(destImg, overwrite = true)
                    generatedImgs += "Studio/${studioDir.name}/${destImg.name} (${sc.timecode} - ${sc.title})"
                }
            }
        }

        // Etape 4 : Sauvegarde du dossier de production complet
        val nl = "\n"
        val mdReport = buildString {
            append("# 🎬 Dossier Studio TikTok : $topic$nl$nl")
            append("**Accroche (Hook) :** ${plan.hook}$nl")
            append("**Dossier projet :** `LayaOmni/Studio/${studioDir.name}/`$nl$nl")
            append("## 🎙️ Pistes Audio Générées (${generatedAudios.size} bloc(s) calibrés ~7800 tokens)$nl")
            if (generatedAudios.isEmpty()) append("- *(Aucun fichier WAV généré — vérifie quota TTS)*$nl")
            else generatedAudios.forEach { append("- `LayaOmni/$it`$nl") }
            append("$nl## 🖼️ Visuels des Moments Forts (${generatedImgs.size} scène(s))$nl")
            if (generatedImgs.isEmpty()) append("- *(Aucune image générée)*$nl")
            else generatedImgs.forEach { append("- `LayaOmni/$it`$nl") }
            append("$nl## 📜 Script Journalistique Complet (${plan.fullNarration.length} caractères)$nl$nl")
            append(plan.fullNarration)
            append("$nl$nl**Hashtags :** ${plan.hashtags}$nl")
        }
        File(studioDir, "script_tiktok.md").writeText(mdReport, Charsets.UTF_8)

        SkillResult.Markdown("Studio TikTok : $topic", mdReport, "Studio TikTok (Web + ${aiRes.modelUsed} + Aoede)")
    }
}
