package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.ModelNature
import com.bennoura.laya.core.ai.SemanticDecision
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
        // ZÉRO mot-clé (2026-12-09) : le préfixe à effacer est supprimé.
        // Le sujet est l'entrée telle quelle (cleanArg de la décision
        // sémantique : le sujet en langage naturel, sans verbe d'action).
        if (!ctx.storageGuard.isStorageReady) {
            return@withContext SkillResult.Error("Stockage non prêt : accorde l'accès à Download/LayaOmni avant de lancer TikTok Studio.")
        }
        val topic = input.trim()

        val slug = topic.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(28).ifBlank { "sujet" }
        val studioDir = File(ctx.storageGuard.rootDir(), "Studio/${slug}_${System.currentTimeMillis() / 1000}").apply { mkdirs() }

        val webFacts = ctx.aiRouter.fetchFreeWebContext(topic)
        val nl = "\n"
        val webSection = if (webFacts.isNotBlank()) {
            "${nl}SOURCES WEB VÉRIFIÉES SUR $topic :${nl}$webFacts${nl}(Base impérativement ton récit sur ces faits réels et précis.)${nl}"
        } else ""

        val baseTpl = ctx.storageGuard.readTikTokStudioPrompt()
        if (baseTpl.isBlank()) {
            return@withContext SkillResult.Error("Consigne TikTok Studio introuvable (System/prompts/tiktok_studio.md).")
        }
        val researchPrompt = "$baseTpl\n\nSujet imposé : \"$topic\"\n$webSection"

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
            SceneBeat("00:00", "$topic — L'Archive s'ouvre", "Mysterious hooded archivist inside a dark stone cavern illuminated by a single dripping candle, opening a massive ancient leather-bound grimoire, chiaroscuro lighting, 8k"),
            SceneBeat("00:20", "$topic — Les pages jaunies", "Extreme close-up of weathered parchment pages turning by candlelight, intricate medieval ink drawings and Latin calligraphy about $topic, deep shadows, 8k"),
            SceneBeat("00:40", "$topic — L'ombre dans la caverne", "Flickering candlelight casting towering monstrous shadows of $topic across damp cavern walls, dark gothic mysticism, 8k"),
            SceneBeat("01:00", "$topic — L'apparition de la bête", "Dark cinematic portrait of $topic emerging from pitch-black mist, glowing eyes, chiaroscuro rim light, dark folklore, 8k"),
            SceneBeat("01:20", "$topic — Les anciens récits", "Ancient stone ruins and forgotten sanctuary haunted by $topic at midnight, fog and moonlight, dark gothic atmosphere, 8k"),
            SceneBeat("01:40", "$topic — La terreur des hommes", "Medieval villagers holding trembling torches in dark narrow alleys as the shadow of $topic passes overhead, moody chiaroscuro, 8k"),
            SceneBeat("02:00", "$topic — Le rituel oublié", "Lone mystic figure standing in a shadowy stone circle facing $topic, arcane relic glowing faintly in the dark, 8k"),
            SceneBeat("02:20", "$topic — Le sceau du grimoire", "Ancient wax seal and iron clasp on an occult bestiary tome beside a burning candle in a dark cave, 8k")
        )
        val extraBeats = listOf(
            SceneBeat("02:40", "$topic — L'enluminure maudite", "Hand-drawn dark medieval bestiary illustration of $topic on aged vellum illuminated by warm candle flame, 8k"),
            SceneBeat("03:00", "$topic — La pierre gravée", "Weathered gothic gargoyle and bas-relief carving of $topic shrouded in nocturnal mist, 8k"),
            SceneBeat("03:20", "$topic — Le murmure des siècles", "Archivist hand tracing faded runes in the open grimoire with candle wax dripping beside it, dark cavern background, 8k"),
            SceneBeat("03:40", "$topic — L'Archive se referme", "Heavy ancient grimoire closing slowly in a dark cavern as the last candle flame flickers out in smoke, 8k")
        )
        val scenes = if (scenesRaw.isNotEmpty()) scenesRaw else defaultBeats.take(6)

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
            val destWav = File(studioDir, "audio_part_${idx + 1}.wav")
            for (attempt in 1..2) {
                // Décision directe TTS_AUDIO (zéro Passe 1 relancée) :
                // le chunk est le script, l'orchestrateur est désactivé.
                val ttsRes = ctx.aiRouter.generate(
                    prompt = chunk,
                    mode = AiMode.FAST_ECONOMY,
                    enableOrchestrator = false,
                    decision = SemanticDecision(ModelNature.TTS_AUDIO, "SIMPLE", cleanArg = chunk)
                ).getOrNull()
                val wavPath = ttsRes?.generatedAudioPath
                if (!wavPath.isNullOrBlank() && File(wavPath).exists()) {
                    if (!File(wavPath).renameTo(destWav)) {
                        File(wavPath).copyTo(destWav, overwrite = true)
                        File(wavPath).delete()
                    }
                    generatedAudios += "Studio/${studioDir.name}/${destWav.name}"
                    break
                }
                if (attempt == 1) kotlinx.coroutines.delay(5000L)
            }
        }

        val slots = arrayOfNulls<String>(scenes.size)
        suspend fun renderBatch(indices: List<Int>) = coroutineScope {
            indices.map { idx ->
                async {
                    val sc = scenes[idx]
                    // Décision directe IMAGE_GEN (zéro Passe 1 relancée) :
                    // le prompt visuel de la scène est le sujet, sans
                    // préfixe à effacer — 12 scènes = 0 décision, pas 12.
                    val imgRes = ctx.aiRouter.generate(
                        prompt = sc.visualPrompt,
                        mode = AiMode.FAST_ECONOMY,
                        enableOrchestrator = false,
                        decision = SemanticDecision(
                            nature = ModelNature.IMAGE_GEN,
                            complexity = "SIMPLE",
                            cleanArg = sc.visualPrompt,
                            visualStyle = com.bennoura.laya.core.ai.VisualStyle.CINEMATIC,
                            skipPromptRefine = true
                        )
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
        scenes.indices.chunked(3).forEach { batch -> renderBatch(batch) }
        repeat(2) {
            val missing = slots.indices.filter { slots[it] == null }
            if (missing.isNotEmpty()) missing.chunked(3).forEach { renderBatch(it) }
        }
        val generatedImgs = slots.filterNotNull()
        val firstSceneFile = studioDir.listFiles()
            ?.firstOrNull { it.isFile && it.name.startsWith("scene_1.") }

        fun buildReport(videoLine: String): String = buildString {
            append("# 🎬 Studio Documentaire : $topic$nl$nl")
            append("**Accroche (Hook) :** $hook$nl")
            append("**Dossier projet :** `LayaOmni/Studio/${studioDir.name}/`$nl")
            append(videoLine).append(nl).append(nl)
            append("## 🎙️ Pistes Audio Générées (${generatedAudios.size} bloc(s))$nl")
            if (generatedAudios.isEmpty()) append("- *(Aucun fichier WAV généré — vérifie quota TTS)*$nl")
            else generatedAudios.forEach { append("- `LayaOmni/$it`$nl") }
            append("$nl## 🖼️ Visuels des Moments Forts (${generatedImgs.size} scène(s))$nl")
            if (generatedImgs.isEmpty()) append("- *(Aucune image générée)*$nl")
            else generatedImgs.forEach { append("- `LayaOmni/$it`$nl") }
            append("$nl## 📜 Script Journalistique Complet (${narration.length} caractères)$nl$nl")
            append(narration)
            append(nl)
        }

        File(studioDir, "script_tiktok.md").writeText(buildReport("**Clip Vidéo Agnès IA :** En cours de génération..."), Charsets.UTF_8)

        val videoRes = scenes.firstOrNull()?.let { sc ->
            ctx.aiRouter.generateVideoViaAgnes(sc.visualPrompt, studioDir, referenceImage = firstSceneFile)
        }
        val videoLine = when {
            videoRes == null -> "**Clip Vidéo Agnès IA :** Aucun plan disponible."
            videoRes.isSuccess -> "**Clip Vidéo Agnès IA :** `LayaOmni/Studio/${studioDir.name}/${videoRes.getOrThrow().name}`"
            else -> "**Clip Vidéo Agnès IA :** ❌ ${videoRes.exceptionOrNull()?.message ?: "échec"}"
        }
        val mdReport = buildReport(videoLine)
        File(studioDir, "script_tiktok.md").writeText(mdReport, Charsets.UTF_8)

        val voiceLabel = ctx.vault?.getTtsVoiceName()?.takeIf { it.isNotBlank() } ?: "TTS"
        SkillResult.Markdown("Studio : $topic", mdReport, "${aiRes.modelUsed} + $voiceLabel")
    }
}
