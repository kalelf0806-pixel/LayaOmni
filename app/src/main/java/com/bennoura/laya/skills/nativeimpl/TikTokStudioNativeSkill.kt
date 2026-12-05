package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class TikTokStudioNativeSkill : NativeSkill {
    override val id = "tiktok_studio"

    private data class SceneBeat(val timecode: String, val title: String, val visualPrompt: String)

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val topic = input
            .replace(Regex("""^.*?(?:vid[eé]o\s+tiktok|script\s+tiktok|mode\s+tiktok|tiktok|documentaire)\s*(?:sur|de|du|des|concernant|:)?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { input.trim() }

        val slug = topic.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(28).ifBlank { "sujet" }
        val studioDir = File(ctx.storageGuard.rootDir(), "Studio/${slug}_${System.currentTimeMillis() / 1000}").apply { mkdirs() }

        val webFacts = ctx.aiRouter.fetchFreeWebContext(topic)
        val nl = "\n"
        val webSection = if (webFacts.isNotBlank()) {
            "${nl}SOURCES WEB VÉRIFIÉES SUR $topic :${nl}$webFacts${nl}(Base impérativement ton récit sur ces faits réels et précis.)${nl}"
        } else ""

        val researchPrompt = """Tu es un grand reporter d'investigation et scénariste documentaire d'élite.
Sujet imposé : "$topic"
$webSection
Rédige un dossier documentaire captivant en respectant STRICTEMENT ce format à balises (sans JSON, sans blocs ```) :

[HOOK]
Une seule phrase d'accroche choc de 15 mots maximum.

[SCENES] (OBLIGATOIRE : écris exactement 8 lignes numérotées de 00:00 à 03:30)
00:00 | Moment fort 1 | Detailed English visual prompt for scene 1
00:30 | Moment fort 2 | Detailed English visual prompt for scene 2
01:00 | Moment fort 3 | Detailed English visual prompt for scene 3
01:30 | Moment fort 4 | Detailed English visual prompt for scene 4
02:00 | Moment fort 5 | Detailed English visual prompt for scene 5
02:30 | Moment fort 6 | Detailed English visual prompt for scene 6
03:00 | Moment fort 7 | Detailed English visual prompt for scene 7
03:30 | Moment fort 8 | Detailed English visual prompt for scene 8

[NARRATION]
Rédige ici le texte intégral de la narration vocale en français (vise entre 4800 et 5300 caractères pour remplir un bloc audio complet de ~7800 tokens).
RÈGLES STRICTES POUR [NARRATION] :
- Uniquement des phrases parlées fluides et naturelles prêtes à être lues à voix haute.
- Zéro titre, zéro didascalie, zéro astérisque, zéro crochet, zéro hashtag, zéro JSON."""

        val aiRes = ctx.aiRouter.generate(
            prompt = researchPrompt,
            mode = AiMode.FAST_ECONOMY,
            jsonOutput = false,
            allowLocalFallback = false,
            useGoogleSearch = false,
            temperature = 0.35
        ).getOrElse {
            return@withContext SkillResult.Error("Échec de l'enquête journalistique TikTok Studio : ${it.message}")
        }

        val raw = aiRes.text
        val hook = raw.substringAfter("[HOOK]", "")
            .substringBefore("[SCENES]")
            .trim()
            .ifBlank { topic }

        val scenesRaw = raw.substringAfter("[SCENES]", "")
            .substringBefore("[NARRATION]")
            .lines()
            .mapNotNull { line ->
                val parts = line.split("|").map { it.trim() }
                if (parts.size >= 3 && parts[2].length > 8) SceneBeat(parts[0], parts[1], parts[2]) else null
            }
        val defaultBeats = listOf(
            SceneBeat("00:00", "$topic — Ouverture", "Epic cinematic wide shot introducing $topic, dramatic atmosphere, ultra detailed, 8k"),
            SceneBeat("00:30", "$topic — Origines", "Ancient historical origins of $topic, atmospheric cinematic lighting, 8k"),
            SceneBeat("01:00", "$topic — Le Mythe", "Dramatic close-up illustration of $topic in full glory, volumetric fog, 8k"),
            SceneBeat("01:30", "$topic — Le Tournant", "Heroic confrontation and turning point of $topic, golden dramatic rays, 8k"),
            SceneBeat("02:00", "$topic — La Légende", "Medieval illuminated chronicle and historic architecture linked to $topic, 8k"),
            SceneBeat("02:30", "$topic — L'Héritage", "Cultural symbol and heritage of $topic across centuries, cinematic art, 8k"),
            SceneBeat("03:00", "$topic — Renaissance Moderne", "Modern artistic and literary tribute to $topic, moody studio lighting, 8k"),
            SceneBeat("03:30", "$topic — Éternité", "Final majestic panoramic view celebrating $topic at dusk, 8k")
        )
        val scenes = (scenesRaw + defaultBeats.drop(scenesRaw.size)).take(8)

        var narration = raw.substringAfter("[NARRATION]", raw)
            .replace(Regex("""[*#\[\]`~_>]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val lastPunct = maxOf(narration.lastIndexOf('.'), narration.lastIndexOf('!'), narration.lastIndexOf('?'))
        if (lastPunct > narration.length / 2) {
            narration = narration.substring(0, lastPunct + 1).trim()
        }

        val chunks = mutableListOf<String>()
        var rem = narration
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
                if (!File(wavPath).renameTo(destWav)) {
                    File(wavPath).copyTo(destWav, overwrite = true)
                    File(wavPath).delete()
                }
                generatedAudios += "Studio/${studioDir.name}/${destWav.name}"
            }
        }

        val generatedImgs = mutableListOf<String>()
        scenes.take(8).forEachIndexed { idx, sc ->
            val imgRes = ctx.aiRouter.generate(
                prompt = "Génère une image : ${sc.visualPrompt}",
                mode = AiMode.FAST_ECONOMY,
                enableOrchestrator = true
            ).getOrNull()
            val imgPath = imgRes?.generatedImagePath
            if (!imgPath.isNullOrBlank() && File(imgPath).exists()) {
                val ext = File(imgPath).extension.ifBlank { "jpg" }
                val destImg = File(studioDir, "scene_${idx + 1}.$ext")
                if (!File(imgPath).renameTo(destImg)) {
                    File(imgPath).copyTo(destImg, overwrite = true)
                    File(imgPath).delete()
                }
                generatedImgs += "Studio/${studioDir.name}/${destImg.name} (${sc.timecode} — ${sc.title})"
            }
        }

        val mdReport = buildString {
            append("# 🎬 Dossier Studio TikTok : $topic$nl$nl")
            append("**Accroche (Hook) :** $hook$nl")
            append("**Dossier projet :** `LayaOmni/Studio/${studioDir.name}/`$nl$nl")
            append("## 🎙️ Pistes Audio Générées (${generatedAudios.size} bloc(s) calibrés ~7800 tokens)$nl")
            if (generatedAudios.isEmpty()) append("- *(Aucun fichier WAV généré — vérifie quota TTS)*$nl")
            else generatedAudios.forEach { append("- `LayaOmni/$it`$nl") }
            append("$nl## 🖼️ Visuels des Moments Forts (${generatedImgs.size} scène(s))$nl")
            if (generatedImgs.isEmpty()) append("- *(Aucune image générée)*$nl")
            else generatedImgs.forEach { append("- `LayaOmni/$it`$nl") }
            append("$nl## 📜 Script Journalistique Complet (${narration.length} caractères)$nl$nl")
            append(narration)
            append(nl)
        }
        File(studioDir, "script_tiktok.md").writeText(mdReport, Charsets.UTF_8)

        SkillResult.Markdown("Studio TikTok : $topic", mdReport, "Studio TikTok (Web + ${aiRes.modelUsed} + Aoede)")
    }
}
