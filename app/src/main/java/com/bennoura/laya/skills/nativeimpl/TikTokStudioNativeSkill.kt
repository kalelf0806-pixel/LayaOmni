package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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

[SCENES] (OBLIGATOIRE : écris exactement 12 plans visuels numérotés de 00:00 à 03:40, un plan toutes les 20 secondes)
00:00 | Plan 1 | Detailed English visual prompt for shot 1
00:20 | Plan 2 | Detailed English visual prompt for shot 2
00:40 | Plan 3 | Detailed English visual prompt for shot 3
01:00 | Plan 4 | Detailed English visual prompt for shot 4
01:20 | Plan 5 | Detailed English visual prompt for shot 5
01:40 | Plan 6 | Detailed English visual prompt for shot 6
02:00 | Plan 7 | Detailed English visual prompt for shot 7
02:20 | Plan 8 | Detailed English visual prompt for shot 8
02:40 | Plan 9 | Detailed English visual prompt for shot 9
03:00 | Plan 10 | Detailed English visual prompt for shot 10
03:20 | Plan 11 | Detailed English visual prompt for shot 11
03:40 | Plan 12 | Detailed English visual prompt for shot 12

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
        val extraBeats = listOf(
            SceneBeat("02:40", "$topic — Les chroniques", "Illuminated medieval chronicle depicting $topic, gold leaf details, 8k"),
            SceneBeat("03:00", "$topic — La mémoire de pierre", "Gothic cathedral stonework and sculpted figure of $topic, dramatic sunlight, 8k"),
            SceneBeat("03:20", "$topic — L'héritage culturel", "Modern cultural tribute and golden trophy inspired by $topic, cinema lighting, 8k"),
            SceneBeat("03:40", "$topic — Éternité", "Majestic panoramic dusk view celebrating $topic, 8k")
        )
        val scenes = (scenesRaw + defaultBeats + extraBeats).take(12)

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

        val slots = arrayOfNulls<String>(scenes.size)
        suspend fun renderBatch(indices: List<Int>) = coroutineScope {
            indices.map { idx ->
                async {
                    val sc = scenes[idx]
                    val imgRes = ctx.aiRouter.generate(
                        prompt = "Génère une image : ${sc.visualPrompt}",
                        mode = AiMode.FAST_ECONOMY,
                        enableOrchestrator = true
                    ).getOrNull()
                    val imgPath = imgRes?.generatedImagePath
                    if (!imgPath.isNullOrBlank() && File(imgPath).exists()) {
                        val ext = File(imgPath).extension.ifBlank { "webp" }
                        val destImg = File(studioDir, "scene_${idx + 1}.$ext")
                        if (!File(imgPath).renameTo(destImg)) {
                            File(imgPath).copyTo(destImg, overwrite = true)
                            File(imgPath).delete()
                        }
                        slots[idx] = "Studio/${studioDir.name}/${destImg.name} (${sc.timecode} — ${sc.title})"
                    }
                }
            }.awaitAll()
        }
        renderBatch((0 until minOf(6, scenes.size)).toList())
        if (scenes.size > 6) renderBatch((6 until scenes.size).toList())
        val missing = slots.indices.filter { slots[it] == null }
        if (missing.isNotEmpty()) renderBatch(missing)
        val generatedImgs = slots.filterNotNull()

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
