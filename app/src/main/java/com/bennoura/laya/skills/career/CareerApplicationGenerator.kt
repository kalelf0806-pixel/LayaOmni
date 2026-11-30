package com.bennoura.laya.skills.career

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.pdf.NativePdfRenderer
import com.bennoura.laya.core.pdf.PdfBlock
import com.bennoura.laya.core.storage.StorageGuard
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

@Serializable data class GeneratedApplicationJson(
    val lang: String = "FR", val company: String = "", val role: String = "", val subject: String = "",
    val salutation: String = "", val opening: String = "", val tech_paragraph: String = "",
    val leadership_paragraph: String = "", val bullets: List<LetterBullet> = emptyList(),
    val closing: String = "", val signoff: String = "", val cv: GeneratedCvBlock = GeneratedCvBlock()
)
@Serializable data class LetterBullet(val lead: String = "", val detail: String = "")
@Serializable data class CvExp(val role: String = "", val company: String = "", val period: String = "", val bullets: List<String> = emptyList())
@Serializable data class CvSkillGroup(val category: String = "", val items: String = "")
@Serializable data class GeneratedCvBlock(
    val headline: String = "", val summary: String = "", val highlights: List<String> = emptyList(),
    val experiences: List<CvExp> = emptyList(), val skills_groups: List<CvSkillGroup> = emptyList(),
    val education: List<String> = emptyList(), val languages: String = ""
)

class CareerApplicationGenerator(
    private val aiRouter: UnifiedAiRouter,
    private val careerDao: CareerProfileDao,
    private val jobDao: JobDao,
    private val pdfRenderer: NativePdfRenderer,
    private val storageGuard: StorageGuard
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    suspend fun generateForJob(jobUid: String): Result<Pair<File, File>> {
        val job = jobDao.getById(jobUid) ?: return Result.failure(IllegalArgumentException("Offre introuvable."))
        val profile = careerDao.getProfile() ?: return Result.failure(IllegalStateException("Profil carrière vide."))

        val prompt = """Expert recrutement technique, ATS et rédaction executive. Détecte la langue de l'offre (FR ou EN) et rédige tout dans cette langue.
Règles strictes : Appuie-toi UNIQUEMENT sur le CORPUS CARRIÈRE. N'invente rien. Ne cite JAMAIS un job board comme entreprise. Inclus 4 expériences dans cv.experiences.
JSON strict : {"lang":"FR ou EN","company":"","role":"Intitulé court sans H/F","subject":"","salutation":"","opening":"","tech_paragraph":"","leadership_paragraph":"","bullets":[{"lead":"","detail":""}],"closing":"","signoff":"","cv":{"headline":"","summary":"","highlights":[""],"experiences":[{"role":"","company":"","period":"","bullets":[""]}],"skills_groups":[{"category":"","items":""}],"education":[""],"languages":""}}
CORPUS CARRIÈRE : ${profile.corpusText}
OFFRE : Titre=${job.title} | Entreprise=${job.company} | Lieu=${job.location}
${job.summary}"""

        val mode = if (job.score >= 12) AiMode.HIGH_QUALITY else AiMode.FAST_ECONOMY
        val aiRes = aiRouter.generate(prompt, mode = mode, jsonOutput = true, temperature = 0.25, allowLocalFallback = false)
            .getOrElse { return Result.failure(it) }

        val rawJson = aiRes.text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
        val parsed = runCatching { json.decodeFromString<GeneratedApplicationJson>(rawJson) }
            .getOrElse { return Result.failure(IllegalStateException("JSON invalide : ${it.message}")) }

        val slug = (parsed.role.ifBlank { job.title }).replace(Regex("[^A-Za-zÀ-ÿ0-9]+"), "_").trim('_').take(48).ifBlank { job.uid }
        val outDir = File(storageGuard.candidaturesDir, job.uid).apply { mkdirs() }
        val isEn = parsed.lang.equals("EN", ignoreCase = true)
        val cvFile = File(outDir, "Ali_Bennoura_${slug}_${if (isEn) "Resume" else "CV"}.pdf")
        val clFile = File(outDir, "Ali_Bennoura_${slug}_${if (isEn) "CoverLetter" else "Lettre"}.pdf")

        pdfRenderer.renderBlocksToPdf(buildCvBlocks(profile, parsed, isEn), cvFile)
        pdfRenderer.renderBlocksToPdf(buildLetterBlocks(profile, parsed, isEn), clFile)
        jobDao.updateArtifacts(job.uid, JobStatus.PDF_READY, cvFile.absolutePath, clFile.absolutePath)
        return Result.success(cvFile to clFile)
    }

    fun recordStatusInCsv(job: JobEntity, csvStatus: String) {
        val csv = storageGuard.suiviCsvFile
        csv.parentFile?.mkdirs()
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val lines = if (csv.exists()) csv.readLines(Charsets.UTF_8).toMutableList() else mutableListOf("\uFEFFUID;Date;Score;Titre;Entreprise;Lien;Statut")
        if (lines.isEmpty() || !lines.first().contains("UID;")) lines.add(0, "\uFEFFUID;Date;Score;Titre;Entreprise;Lien;Statut")
        val newRow = "${job.uid};$today;${job.score};${job.title.replace(';', ',')};${job.company.replace(';', ',')};${job.url};$csvStatus"
        val idx = lines.indexOfFirst { it.startsWith("${job.uid};") }
        if (idx >= 0) lines[idx] = newRow else lines.add(newRow)
        csv.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
    }

    private fun buildCvBlocks(profile: CareerProfileEntity, d: GeneratedApplicationJson, isEn: Boolean): List<PdfBlock> = buildList {
        val dateStr = SimpleDateFormat(if (isEn) "MMMM dd, yyyy" else "dd/MM/yyyy", if (isEn) Locale.ENGLISH else Locale.FRENCH).format(Date())
        add(PdfBlock.Header(profile.fullName, "${d.cv.headline.ifBlank { d.role }}\n${profile.address}\n${profile.contactLine}", profile.availabilityBadge, "Paris, $dateStr"))
        add(PdfBlock.Section(if (isEn) "EXECUTIVE SUMMARY" else "PROFIL"))
        add(PdfBlock.Paragraph(d.cv.summary))
        val hl = d.cv.highlights.take(5).filter { it.isNotBlank() }.joinToString("  |  ")
        if (hl.isNotBlank()) add(PdfBlock.Paragraph(hl))
        add(PdfBlock.Section(if (isEn) "EXPERIENCE" else "EXPÉRIENCES PROFESSIONNELLES"))
        for (e in d.cv.experiences.take(5)) {
            add(PdfBlock.ExpHeader(e.role, e.company, e.period))
            e.bullets.take(4).filter { it.isNotBlank() }.forEach { add(PdfBlock.Bullet("", it)) }
        }
        add(PdfBlock.Section(if (isEn) "CORE SKILLS" else "COMPÉTENCES CLÉS"))
        d.cv.skills_groups.take(6).filter { it.category.isNotBlank() && it.items.isNotBlank() }.forEach { add(PdfBlock.Bullet(it.category, it.items)) }
        add(PdfBlock.Section(if (isEn) "EDUCATION & CERTIFICATIONS" else "FORMATION & CERTIFICATIONS"))
        d.cv.education.take(4).filter { it.isNotBlank() }.forEach { add(PdfBlock.Bullet("", it)) }
        if (d.cv.languages.isNotBlank()) { add(PdfBlock.Section(if (isEn) "LANGUAGES" else "LANGUES")); add(PdfBlock.Paragraph(d.cv.languages)) }
    }

    private fun buildLetterBlocks(profile: CareerProfileEntity, d: GeneratedApplicationJson, isEn: Boolean): List<PdfBlock> = buildList {
        val dateStr = SimpleDateFormat(if (isEn) "MMMM dd, yyyy" else "dd/MM/yyyy", if (isEn) Locale.ENGLISH else Locale.FRENCH).format(Date())
        val cleanComp = if (Regex("^(free[- ]?work|hello[- ]?work|arbeitnow|france\\s*travail|linkedin)$", RegexOption.IGNORE_CASE).matches(d.company.trim())) "" else d.company.trim()
        add(PdfBlock.Header(profile.fullName, "${profile.address}\n${profile.contactLine}", profile.availabilityBadge, "Paris, $dateStr${if (cleanComp.isNotBlank()) "\n$cleanComp" else ""}"))
        if (d.subject.isNotBlank()) add(PdfBlock.HighlightBox(d.subject))
        if (d.salutation.isNotBlank()) add(PdfBlock.Paragraph(d.salutation))
        if (d.opening.isNotBlank()) add(PdfBlock.Paragraph(d.opening))
        if (d.tech_paragraph.isNotBlank()) add(PdfBlock.Paragraph(d.tech_paragraph))
        if (d.leadership_paragraph.isNotBlank()) add(PdfBlock.Paragraph(d.leadership_paragraph))
        if (d.bullets.isNotEmpty()) {
            add(PdfBlock.Paragraph("", boldPrefix = if (isEn) "Key highlights:" else "Apports clés :"))
            d.bullets.take(4).filter { it.lead.isNotBlank() && it.detail.isNotBlank() }.forEach { add(PdfBlock.Bullet(it.lead, it.detail)) }
        }
        if (d.closing.isNotBlank()) add(PdfBlock.Paragraph(d.closing))
        if (d.signoff.isNotBlank()) add(PdfBlock.Paragraph(d.signoff))
        add(PdfBlock.Paragraph("", boldPrefix = profile.fullName))
    }
}
