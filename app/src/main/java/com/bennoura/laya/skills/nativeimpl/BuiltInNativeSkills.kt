package com.bennoura.laya.skills.nativeimpl

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.DynamicModelDiscovery
import com.bennoura.laya.core.ai.LocalGemmaEngine
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.voice.VoiceBriefingEngine
import com.bennoura.laya.skills.coder.PolyglotCoderEngine
import com.bennoura.laya.skills.core.*
import com.bennoura.laya.skills.outlook.OutlookImapEngine
import com.bennoura.laya.skills.science.MedicalAkinatorEngine
import com.bennoura.laya.skills.science.SciencePipelineEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder

class JobRadarNativeSkill : NativeSkill {
    override val id = "job_radar"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult =
        SkillResult.Markdown("Job Radar", "${ctx.jobRadar.scanAndStore(extraQuery = input)} nouvelle(s) offre(s) retenue(s) dans Emploi.")
}

class ImapSyncNativeSkill(private val imapEngine: OutlookImapEngine) : NativeSkill {
    override val id = "imap_sync"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult =
        imapEngine.syncInboxAndDrafts().fold({ SkillResult.Markdown("Outlook IMAP", it) }, { SkillResult.Error(it.message ?: "Erreur IMAP") })
}

class VoiceBriefingNativeSkill(private val jobDao: JobDao, private val mailDao: MailEventDao, private val voice: VoiceBriefingEngine) : NativeSkill {
    override val id = "voice_briefing"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val jobs = jobDao.getAllJobsSnapshot()
        val drafts = mailDao.observePendingDrafts().first()
        val actives = jobs.count { it.status in setOf(JobStatus.APPLIED, JobStatus.ACK_RECEIVED) }
        val acks = jobs.count { it.status == JobStatus.ACK_RECEIVED }
        val interviews = jobs.count { it.status == JobStatus.INTERVIEW }
        val ready = jobs.count { it.status == JobStatus.PDF_READY }
        val txt = buildString {
            append("Bonjour. Voici ton briefing candidatures. ")
            append("Tu as $actives candidatures actives, dont $acks accusés de réception. ")
            if (interviews > 0) append("Tu as $interviews entretien en cours. ")
            if (drafts.isNotEmpty()) append("Tu as ${drafts.size} brouillon de réponse prêt. ")
            if (ready > 0) append("$ready dossier PDF attend ton envoi.")
        }
        voice.speakFrench(txt)
        return SkillResult.Markdown("Briefing Vocal Laya", txt)
    }
}

class ScienceResearchNativeSkill(private val science: SciencePipelineEngine) : NativeSkill {
    override val id = "science_research"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        if (input.isBlank()) return SkillResult.Error("Précise un sujet scientifique.")
        return science.runResearch(input, "Synthese_Scientifique") {}.fold(
            { SkillResult.Files("Synthèse Scientifique", "Rapport généré (${it.docCount} docs) dans Download/LayaOmni/Science/.", listOfNotNull(it.markdownPath, it.pdfPath)) },
            { SkillResult.Error(it.message ?: "Erreur science") }
        )
    }
}

class MedicalFtsNativeSkill(private val akinator: MedicalAkinatorEngine) : NativeSkill {
    override val id = "medical_fts_lookup"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        if (input.isBlank()) return SkillResult.Error("Indique une pathologie ou des symptômes.")
        val recs = akinator.searchByDiseaseName(input, 3).getOrElse { return SkillResult.Error(it.message ?: "Erreur base médicale") }
        if (recs.isEmpty()) return SkillResult.Markdown("Base Médicale", "Aucune pathologie trouvée pour '$input'.")
        val top = recs.first()
        return akinator.explainRecordWithAi(top, input).fold(
            { SkillResult.Markdown("Fiche Médicale : ${top.nom}", it) },
            { SkillResult.Markdown("Fiche brute (${top.nom})", top.toDetailedMarkdown()) }
        )
    }
}

class PolyglotCoderNativeSkill(private val coder: PolyglotCoderEngine) : NativeSkill {
    override val id = "polyglot_coder"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult =
        coder.run(input).fold(
            onSuccess = { res ->
                val filesNote = if (res.outputFiles.isNotEmpty()) "\n\n📁 Fichiers créés : ${res.outputFiles.joinToString { it.name }}" else ""
                SkillResult.Markdown(res.title, res.markdown + filesNote, res.modelUsed)
            },
            onFailure = { SkillResult.Error(it.message ?: "Erreur Codeur Polyglotte") }
        )
}

/**
 * Implémentation authentique du Google Elephant-Goldfish Model (EGM) :
 * 1) L'Éléphant (session complète) rédige la spécification d'architecture.
 * 2) Des reviewers Goldfish STATELESS (history = emptyList(), mémoire vierge) auditent la spec à froid.
 * 3) L'Éléphant résout les failles et exporte la Spec Durcie v1.0 dans Download/LayaOmni/Skills/.
 */
class ElephantGoldfishNativeSkill : NativeSkill {
    override val id = "elephant_goldfish"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        if (input.isBlank()) {
            return SkillResult.Markdown(
                "Elephant-Goldfish Model (EGM)",
                "Décris ton projet, architecture ou problème à spécifier.\n\n**Comment fonctionne EGM :**\n1. **Phase Éléphant** : rédige la Spécification Technique / RFC complète.\n2. **Phase Goldfish (Mémoire Zéro)** : panel indépendant *stateless* (sans aucun historique) qui audite la spec à froid sous 3 angles (Compréhension, Edge Cases, Sécurité/Hypothèses) sans flatterie.\n3. **Résolution** : produit la Spec Finale Durcie prête à coder dans `Download/LayaOmni/Skills/`."
            )
        }

        // Phase 1 : Éléphant rédige le draft de spécification (FAST_ECONOMY)
        val elephantPrompt = """
[MODE ÉLÉPHANT — ARCHITECTE PRINCIPAL]
Ne génère PAS de code final. Rédige une Spécification Technique / RFC concise, autonome et rigoureuse (800-1200 mots max) pour :
"$input"

Sections obligatoires :
1. Objectif & Périmètre (In / Out of Scope)
2. Architecture, Contrats, API Android/Système & Permissions exactes
3. Flux de données, Consommation RAM/ROM/Batterie & États
4. Risques techniques, Edge Cases & Critères d'acceptation vérifiables
""".trimIndent()

        val draftRes = ctx.aiRouter.generate(
            elephantPrompt,
            mode = AiMode.FAST_ECONOMY,
            temperature = 0.2,
            history = emptyList(),
            keepLocalConversation = false
        ).getOrElse { return SkillResult.Error("Phase Éléphant échouée : ${it.message}") }

        val specDraft = draftRes.text

        // Phase 2 : Panel Goldfish STRICTEMENT STATELESS (mémoire zéro, 0 historique, sans collision multi-requêtes)
        val goldfishSys = "Tu es un panel de 3 agents Goldfish sans AUCUNE mémoire préalable du projet. Ne flatte jamais l'auteur. Audite uniquement le document fourni ci-dessous."
        val goldfishPrompt = """
SPÉCIFICATION À AUDITER À FROID (mémoire zéro) :

${specDraft.take(14_000)}

Produis 3 audits courts et impitoyables :
### Goldfish #1 — Test de Compréhension Pure
Reformule brièvement l'architecture comprise depuis la spec seule, puis liste CHAQUE ambiguïté ou décision manquante qui empêcherait de coder sans deviner.
### Goldfish #2 — Chasseur d'Edge Cases & Défaillances
Liste les cas limites, restrictions OS/Constructeur, pannes RAM/Batterie/Réseau et conditions de course non couverts.
### Goldfish #3 — Audit Hypothèses Cachées & Sécurité
Identifie toutes les hypothèses implicites non vérifiées, permissions manquantes et risques sécurité.
""".trimIndent()

        val critiquesText = ctx.aiRouter.generate(
            prompt = goldfishPrompt,
            systemInstruction = goldfishSys,
            mode = AiMode.FAST_ECONOMY,
            temperature = 0.1,
            history = emptyList(),
            keepLocalConversation = false
        ).fold({ it.text }, { "Audit Goldfish indisponible : ${it.message}" })

        // Phase 3 : Résolution par l'Éléphant -> Spec Durcie v1.0
        val resolvePrompt = """
[MODE ÉLÉPHANT — RÉSOLUTION FINALE]
Intègre toutes les failles valides relevées par le panel Goldfish, lève chaque ambiguïté et produis la **Spécification Finale Durcie v1.0** prête pour implémentation (avec une section finale 'Décisions & Failles résolues' et le plan d'implémentation étape par étape).

SPEC INITIALE :
${specDraft.take(10_000)}

AUDITS GOLDFISH :
${critiquesText.take(10_000)}
""".trimIndent()

        val finalSpec = ctx.aiRouter.generate(
            resolvePrompt,
            mode = AiMode.FAST_ECONOMY,
            temperature = 0.15,
            history = emptyList(),
            keepLocalConversation = false
        ).getOrElse { return SkillResult.Error("Résolution Éléphant échouée : ${it.message}") }

        val fullReport = buildString {
            append("# Elephant-Goldfish Spec — ${input.take(55)}\n\n")
            append("## 1. Spécification Finale Durcie (Éléphant v1.0)\n")
            append(finalSpec.text).append("\n\n---\n")
            append("## 2. Audit du Panel Goldfish (Stateless • Mémoire Zéro)\n")
            append(critiquesText)
        }

        val slug = input.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(28).ifBlank { "spec" }
        val outFile = File(ctx.storageGuard.skillsDir, "EGM_${slug}_${System.currentTimeMillis() / 1000}.md")
        outFile.writeText(fullReport, Charsets.UTF_8)

        return SkillResult.Markdown(
            "Elephant-Goldfish Model (EGM)",
            "$fullReport\n\n📁 Sauvegardé : Download/LayaOmni/Skills/${outFile.name}",
            finalSpec.modelUsed
        )
    }
}

class WebScrapeNativeSkill : NativeSkill {
    override val id = "web_scrape"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val url = Regex("""https?://\S+""").find(input)?.value ?: "https://example.com"
        runCatching {
            ctx.http.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val doc = Jsoup.parse(resp.body?.string().orEmpty(), url)
                doc.select("script, style, nav, footer, noscript, svg").remove()
                SkillResult.Markdown("Web Scrape : ${doc.title().ifBlank { url }}", doc.body().text().take(6000))
            }
        }.getOrElse { SkillResult.Error("Erreur web_scrape : ${it.message}") }
    }
}

class PingDiagNativeSkill : NativeSkill {
    override val id = "ping_diag"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val host = Regex("""[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}|(?:\d{1,3}\.){3}\d{1,3}""").find(input)?.value ?: "1.1.1.1"
        val latencies = mutableListOf<Long>()
        repeat(3) {
            val t0 = System.nanoTime()
            runCatching { Socket().use { it.connect(InetSocketAddress(host, 443), 3000) }; latencies += (System.nanoTime() - t0) / 1_000_000L }
        }
        if (latencies.isEmpty()) SkillResult.Error("Hôte injoignable : $host:443")
        else SkillResult.Markdown("Diagnostic Réseau ($host)", "TCP/443 OK | Min:${latencies.min()}ms Moy:${latencies.average().toInt()}ms Max:${latencies.max()}ms")
    }
}

class WeatherNativeSkill : NativeSkill {
    override val id = "weather_now"

    private fun extractCity(raw: String): String {
        var c = raw.trim()
        c = c.replace(Regex("""[?!.,]+"""), " ")
        c = c.replace(
            Regex("""\b(quel|quelle|temps|fait-il|fait|il|m[eé]t[eé]o|pr[eé]visions?|en ce moment|aujourd'hui|actuellement|maintenant|dehors|demain|donne|moi|la|le|du|de|pour|sur|à|a)\b""", RegexOption.IGNORE_CASE),
            " "
        )
        c = c.replace(Regex("\\s+"), " ").trim()
        return c.ifBlank { "Paris" }
    }

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val cleanIn = input.replace(Regex("""\b(dehors|en ce moment|actuellement|maintenant|aujourd'hui)\b""", RegexOption.IGNORE_CASE), " ").replace(Regex("""\s+"""), " ").trim()
        val city = extractCity(cleanIn)
        if (city.lowercase() in setOf("mars", "uranus", "venus", "vénus", "jupiter", "saturne", "mercure", "neptune", "pluton", "lune", "soleil")) return@withContext SkillResult.Error("Hors atmosphère terrestre ($city)")
        val wttr = runCatching {
            ctx.http.newCall(Request.Builder().url("https://wttr.in/${URLEncoder.encode(city, "UTF-8")}?format=3").header("User-Agent", "curl/8.0").build())
                .execute().use { resp ->
                    val b = resp.body?.string().orEmpty().trim()
                    if (!resp.isSuccessful || "error" in b.lowercase() || "not found" in b.lowercase() || "unknown" in b.lowercase()) null else b
                }
        }.getOrNull()

        if (!wttr.isNullOrBlank()) {
            return@withContext SkillResult.Markdown("Météo $city", wttr)
        }

        // Repli gratuit Open-Meteo (sans cle, sans OpenCage)
        runCatching {
            val geoRaw = ctx.http.newCall(
                Request.Builder().url("https://geocoding-api.open-meteo.com/v1/search?name=${URLEncoder.encode(city, "UTF-8")}&count=1&language=fr").build()
            ).execute().use { it.body?.string().orEmpty() }
            val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val first = kotlinx.serialization.json.Json.parseToJsonElement(geoRaw)
                .let { it as? kotlinx.serialization.json.JsonObject }
                ?.get("results")?.let { it as? kotlinx.serialization.json.JsonArray }
                ?.firstOrNull()?.let { it as? kotlinx.serialization.json.JsonObject }
                ?: error("Ville '$city' introuvable")
            val lat = first["latitude"]?.toString() ?: error("Latitude absente")
            val lon = first["longitude"]?.toString() ?: error("Longitude absente")
            val label = first["name"]?.toString()?.trim('"') ?: city

            val wRaw = ctx.http.newCall(
                Request.Builder().url("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,wind_speed_10m,relative_humidity_2m").build()
            ).execute().use { it.body?.string().orEmpty() }
            val cur = kotlinx.serialization.json.Json.parseToJsonElement(wRaw)
                .let { it as? kotlinx.serialization.json.JsonObject }
                ?.get("current")?.let { it as? kotlinx.serialization.json.JsonObject }
                ?: error("Données météo absentes")
            val temp = cur["temperature_2m"]?.toString() ?: "?"
            val wind = cur["wind_speed_10m"]?.toString() ?: "?"
            val hum = cur["relative_humidity_2m"]?.toString() ?: "?"
            SkillResult.Markdown("Météo $label (Open-Meteo)", "🌡️ Température : ${temp}°C • 💨 Vent : ${wind} km/h • 💧 Humidité : ${hum}%")
        }.getOrElse { SkillResult.Error("Erreur météo ($city) : ${it.message}") }
    }
}

class StorageCleanerNativeSkill(private val localGemma: LocalGemmaEngine, private val voice: VoiceBriefingEngine) : NativeSkill {
    override val id = "storage_cleaner"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val before = ctx.storageGuard.totalUsedBytes() / 1048576.0
        ctx.storageGuard.cleanOrphanedTempFiles(); localGemma.unload(); voice.stopAndRelease(); System.gc()
        val after = ctx.storageGuard.totalUsedBytes() / 1048576.0
        return SkillResult.Markdown("Nettoyage RAM & ROM", String.format("- Gemma 4 & TTS libérés.\n- LayaOmni : %.2f Mo -> %.2f Mo", before, after))
    }
}

class DeviceHealthNativeSkill(private val context: Context) : NativeSkill {
    override val id = "device_health"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val stat = StatFs(Environment.getDataDirectory().path)
        return SkillResult.Markdown("Santé Système", String.format("- RAM libre : %d / %d Mo\n- Stockage libre : %.2f Go\n- Dossier LayaOmni : %.2f Mo", mi.availMem / 1048576, mi.totalMem / 1048576, (stat.availableBlocksLong * stat.blockSizeLong) / 1073741824.0, ctx.storageGuard.totalUsedBytes() / 1048576.0))
    }
}

class GeminiQuotaDiagNativeSkill(private val vault: SecretVault, private val discovery: DynamicModelDiscovery) : NativeSkill {
    override val id = "gemini_quota_diag"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val keys = vault.getGeminiApiKeys()
        if (keys.isEmpty()) return SkillResult.Error("Aucune clé API Gemini dans Système.")
        val sb = StringBuilder("Jour Pacifique : ${ctx.aiRouter.pacificDay()} | ${keys.size} clé(s)\n\n")
        keys.forEachIndexed { idx, k ->
            val models = discovery.discoverGeminiModels(k, preferQuality = false, forceRefresh = true)
            sb.append("### Clé #${idx + 1} (${models.size} modèles live - 0 token)\n")
            models.take(8).forEach { sb.append("- **${it.id}** | RPD:${it.rpdLimit} in:${it.inputLimit} out:${it.outputLimit}\n") }
            sb.append("\n")
        }
        if (discovery.liveAudioModels.isNotEmpty()) sb.append("### API Live (Illimités)\n" + discovery.liveAudioModels.joinToString(", "))
        return SkillResult.Markdown("Découverte Multi-Clés 0-Token", sb.toString())
    }
}
