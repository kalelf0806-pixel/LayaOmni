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
        val topic = input.trim()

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
IDENTITÉ DE LA CHAÎNE « L'ARCHIVE DE L'OMBRE » (OBLIGATOIRE) :
- Tu incarnes le Gardien de « L'Archive de l'Ombre », un archiviste solitaire assis au fond d'une caverne silencieuse, éclairé par la flamme vacillante d'une bougie, feuilletant un vieux grimoire relié de cuir pour révéler les créatures oubliées du bestiaire.
- Ton ton est sombre, mystique, grave, lent et hypnotique (écrit pour la voix profonde de Charon). Fais ressentir l'ouverture du grimoire, l'odeur de l'encre ancienne et le frisson des siècles, tout en restant 100 % fidèle aux faits historiques et folkloriques.
- Pour chaque plan de [SCENES], intègre l'esthétique sombre de la chaîne : candlelit cavern, aged leather grimoire, chiaroscuro candlelight, dark gothic folklore, deep shadows, 8k.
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
        while (rem.length > 8000) {
            val cut = rem.lastIndexOf('.', 8000).takeIf { it > 4000 }
                ?: rem.lastIndexOf(' ', 8000).takeIf { it > 4000 }
                ?: 8000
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
                        decision = SemanticDecision(ModelNature.IMAGE_GEN, "SIMPLE", cleanArg = sc.visualPrompt)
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
        val videoFile = scenes.firstOrNull()?.let { sc ->
            ctx.aiRouter.generateVideoViaAgnes(sc.visualPrompt, studioDir).getOrNull()
        }

        val mdReport = buildString {
            append("# 🕯️ L'Archive de l'Ombre — Dossier Bestiaire : $topic$nl$nl")
            append("**Accroche (Hook) :** $hook$nl")
            append("**Dossier projet :** `LayaOmni/Studio/${studioDir.name}/`$nl"); if (videoFile != null) append("**Clip Vidéo Agnès IA :** `LayaOmni/Studio/${studioDir.name}/${videoFile.name}`$nl"); append(nl)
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

        SkillResult.Markdown("L'Archive de l'Ombre : $topic", mdReport, "L'Archive de l'Ombre (${aiRes.modelUsed} + ${ctx.vault?.getTtsVoiceName() ?: "Charon"})")
    }
}
