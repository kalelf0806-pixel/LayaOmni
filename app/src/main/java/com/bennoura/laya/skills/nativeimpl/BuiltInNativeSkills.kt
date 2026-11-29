package com.bennoura.laya.skills.nativeimpl

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.DynamicModelDiscovery
import com.bennoura.laya.core.ai.LocalGemmaEngine
import com.bennoura.laya.core.db.JobDao
import com.bennoura.laya.core.db.JobStatus
import com.bennoura.laya.core.db.MailEventDao
import com.bennoura.laya.core.db.OfflineVaultReader
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.voice.VoiceBriefingEngine
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import com.bennoura.laya.skills.outlook.OutlookImapEngine
import com.bennoura.laya.skills.science.SciencePipelineEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder

class JobRadarNativeSkill : NativeSkill {
    override val id = "job_radar"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val count = ctx.jobRadar.scanAndStore(extraQuery = input)
        return SkillResult.Markdown("Job Radar", "$count nouvelle(s) offre(s) retenue(s) dans l'onglet Emploi.")
    }
}

class ImapSyncNativeSkill(private val imapEngine: OutlookImapEngine) : NativeSkill {
    override val id = "imap_sync"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult =
        imapEngine.syncInboxAndDrafts().fold(
            onSuccess = { SkillResult.Markdown("Synchronisation Outlook IMAP", it) },
            onFailure = { SkillResult.Error(it.message ?: "Erreur IMAP") }
        )
}

class VoiceBriefingNativeSkill(
    private val jobDao: JobDao,
    private val mailDao: MailEventDao,
    private val voice: VoiceBriefingEngine
) : NativeSkill {
    override val id = "voice_briefing"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val jobs = jobDao.getAllJobsSnapshot()
        val drafts = mailDao.observePendingDrafts().first()
        val actives = jobs.count { it.status in setOf(JobStatus.APPLIED, JobStatus.ACK_RECEIVED) }
        val acks = jobs.count { it.status == JobStatus.ACK_RECEIVED }
        val interviews = jobs.count { it.status == JobStatus.INTERVIEW }
        val ready = jobs.count { it.status == JobStatus.PDF_READY }
        val txt = buildString {
            append("Bonjour Ali. Voici ton briefing candidatures. ")
            append("Tu as $actives candidatures actives, dont $acks accusés de réception. ")
            if (interviews > 0) append("Bonne nouvelle : tu as $interviews entretien en cours. ")
            if (drafts.isNotEmpty()) append("Tu as ${drafts.size} brouillon de réponse recruteur prêt. ")
            if (ready > 0) append("Enfin, $ready dossier PDF attend ton envoi.")
        }
        voice.speakFrench(txt)
        return SkillResult.Markdown("Briefing Vocal Laya", txt)
    }
}

class ScienceResearchNativeSkill(private val science: SciencePipelineEngine) : NativeSkill {
    override val id = "science_research"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        if (input.isBlank()) return SkillResult.Error("Précise un sujet scientifique (ex: lattice + automate).")
        return science.runResearch(input, "Synthese_Scientifique") {}.fold(
            onSuccess = { SkillResult.Files("Synthèse Scientifique", "Rapport généré (${it.docCount} docs) dans Labo Science.", listOfNotNull(it.markdownPath, it.pdfPath)) },
            onFailure = { SkillResult.Error(it.message ?: "Erreur pipeline science") }
        )
    }
}

class MedicalFtsNativeSkill(private val vault: SecretVault, private val reader: OfflineVaultReader) : NativeSkill {
    override val id = "medical_fts_lookup"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        if (input.isBlank()) return SkillResult.Error("Indique une pathologie ou des symptômes.")
        val raw = reader.searchDatabase(vault.getMedicalDbPath(), input, limit = 4)
            .getOrElse { return SkillResult.Error(it.message ?: "Erreur lecture base médicale") }
        val prompt = "Outil documentaire médical hors-ligne uniquement (sans avis médical personnalisé). Synthétise objectivement les pistes issues de ces fiches pour '$input' et rappelle de consulter un médecin :\n\n$raw"
        return ctx.aiRouter.generate(prompt, mode = AiMode.OFFLINE_LOCAL).fold(
            onSuccess = { SkillResult.Markdown("Base Médicale (Hors-ligne)", it.text, it.modelUsed) },
            onFailure = { SkillResult.Markdown("Fiches brutes (medical_fts.db)", raw) }
        )
    }
}

class ObsidianVaultNativeSkill(private val vault: SecretVault, private val reader: OfflineVaultReader) : NativeSkill {
    override val id = "obsidian_vault_search"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        if (input.isBlank()) return SkillResult.Error("Précise des mots-clés pour chercher dans Obsidian.")
        val raw = reader.searchDatabase(vault.getObsidianDbPath(), input, limit = 4)
            .getOrElse { return SkillResult.Error(it.message ?: "Erreur lecture Obsidian DB") }
        return SkillResult.Markdown("Résultats Obsidian (.brain_memory.db)", raw)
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
                SkillResult.Markdown("Web Scrape : ${doc.title().ifBlank { url }}", doc.body()?.text().orEmpty().take(6000))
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
            runCatching {
                Socket().use { it.connect(InetSocketAddress(host, 443), 3000) }
                latencies += (System.nanoTime() - t0) / 1_000_000L
            }
        }
        if (latencies.isEmpty()) SkillResult.Error("Hôte injoignable : $host:443")
        else SkillResult.Markdown("Diagnostic Réseau ($host)", "Connectivité TCP/443 OK\n- Min: ${latencies.min()} ms\n- Moy: ${latencies.average().toInt()} ms\n- Max: ${latencies.max()} ms")
    }
}

class WeatherNativeSkill : NativeSkill {
    override val id = "weather_now"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val city = input.trim().ifBlank { "Paris" }
        val url = "https://wttr.in/${URLEncoder.encode(city, "UTF-8")}?format=3"
        runCatching {
            ctx.http.newCall(Request.Builder().url(url).header("User-Agent", "curl/8.0").build()).execute().use {
                SkillResult.Markdown("Météo $city", it.body?.string().orEmpty().trim())
            }
        }.getOrElse { SkillResult.Error("Erreur météo : ${it.message}") }
    }
}

class StorageCleanerNativeSkill(private val localGemma: LocalGemmaEngine, private val voice: VoiceBriefingEngine) : NativeSkill {
    override val id = "storage_cleaner"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val before = ctx.storageGuard.totalUsedBytes() / (1024.0 * 1024.0)
        ctx.storageGuard.cleanOrphanedTempFiles()
        localGemma.unload()
        voice.stopAndRelease()
        System.gc()
        val after = ctx.storageGuard.totalUsedBytes() / (1024.0 * 1024.0)
        return SkillResult.Markdown("Nettoyage RAM & ROM", String.format("- Gemma 4 & TTS libérés.\n- Espace cache+fichiers : %.2f Mo -> %.2f Mo", before, after))
    }
}

class DeviceHealthNativeSkill(private val context: Context) : NativeSkill {
    override val id = "device_health"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val stat = StatFs(Environment.getDataDirectory().path)
        return SkillResult.Markdown(
            "Santé Système",
            String.format("- RAM libre : %d Mo / %d Mo\n- Stockage libre : %.2f Go\n- Espace app : %.2f Mo",
                mi.availMem / 1048576, mi.totalMem / 1048576,
                (stat.availableBlocksLong * stat.blockSizeLong) / 1073741824.0,
                ctx.storageGuard.totalUsedBytes() / 1048576.0)
        )
    }
}

class GeminiQuotaDiagNativeSkill(private val vault: SecretVault, private val discovery: DynamicModelDiscovery) : NativeSkill {
    override val id = "gemini_quota_diag"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val key = vault.getGeminiApiKey().orEmpty()
        if (key.isBlank()) return SkillResult.Error("Clé API Gemini absente dans Système.")
        val models = discovery.discoverGeminiModels(key, preferQuality = false, forceRefresh = true)
        val listTxt = models.joinToString("\n") { "- **${it.id}** [${it.apiVersion}] | in:${it.inputLimit} out:${it.outputLimit} | score:${"%.1f".format(it.dynamicScore)}" }
        return SkillResult.Markdown("Découverte 0-Token (${models.size} modèles live)", "Jour Pacifique : `${ctx.aiRouter.pacificDay()}`\n\n$listTxt")
    }
}
