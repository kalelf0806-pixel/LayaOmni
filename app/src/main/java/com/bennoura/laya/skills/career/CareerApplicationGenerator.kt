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
        val targetRole = normalizeJobTitle(job.title)

        val prompt = """
Expert recrutement technique, ATS (Workday/Greenhouse/Taleo) et rédaction executive.
Détecte la langue de l'offre (FR ou EN) et rédige tout dans cette langue.
RÈGLES ATS & VÉRACITÉ STRICTES :
1. Appuie-toi UNIQUEMENT sur les faits, expériences, diplômes et outils du CORPUS CARRIÈRE. N'invente rien.
2. "role" et "cv.headline" DOIVENT être EXACTEMENT le poste visé : "$targetRole" (ne mets JAMAIS plusieurs intitulés séparés par /).
3. Pour passer #1 dans les filtres ATS : réutilise les mots-clés techniques/métiers exacts de l'OFFRE (qui sont vrais dans le CORPUS) dans "cv.summary", "cv.highlights", les "bullets" d'expérience et "cv.skills_groups".
4. Dans la lettre : fournis exactement 4 objets dans "bullets" avec preuves chiffrées du corpus. Ne cite jamais un job board comme entreprise.
5. Inclus 4 expériences pertinentes dans "cv.experiences" (3 réalisations concises chacune) pour tenir sur 1 page A4.

JSON STRICT :
{"lang":"FR ou EN","company":"","role":"$targetRole","subject":"Candidature au poste de $targetRole","salutation":"","opening":"","tech_paragraph":"","leadership_paragraph":"","bullets":[{"lead":"","detail":""}],"closing":"","signoff":"","cv":{"headline":"$targetRole","summary":"","highlights":["","","",""],"experiences":[{"role":"","company":"","period":"","bullets":["","",""]}],"skills_groups":[{"category":"","items":""}],"education":[""],"languages":""}}

CORPUS CARRIÈRE :
${profile.corpusText}

OFFRE VISÉE :
Poste exact : $targetRole
Entreprise : ${job.company} | Lieu : ${job.location}
Mots-clés détectés : ${job.matchedKeywords}
Description :
${job.summary}
""".trimIndent()

        val aiRes = aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.2, allowLocalFallback = false)
            .getOrElse { return Result.failure(it) }

        val rawJson = aiRes.text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
        val parsedRaw = runCatching { json.decodeFromString<GeneratedApplicationJson>(rawJson) }
            .getOrElse { return Result.failure(IllegalStateException("JSON invalide : ${it.message}")) }

        // Verrouillage Kotlin : garantit l'intitule exact du poste sur le CV et l'objet de la lettre
        val forcedHeadline = if (parsedRaw.cv.headline.count { it == '/' } >= 2 || parsedRaw.cv.headline.isBlank()) targetRole else parsedRaw.cv.headline
        val parsed = parsedRaw.copy(
            role = targetRole,
            subject = parsedRaw.subject.ifBlank { if (parsedRaw.lang.equals("EN", true)) "Application for $targetRole" else "Candidature au poste de $targetRole" },
            cv = parsedRaw.cv.copy(headline = forcedHeadline)
        )

        val slug = targetRole.replace(Regex("[^A-Za-zÀ-ÿ0-9]+"), "_").trim('_').take(48).ifBlank { job.uid }
        val outDir = File(storageGuard.candidaturesDir, job.uid).apply { mkdirs() }
        val isEn = parsed.lang.equals("EN", ignoreCase = true)
        val cvFile = File(outDir, "Ali_Bennoura_${slug}_${if (isEn) "Resume" else "CV"}.pdf")
        val clFile = File(outDir, "Ali_Bennoura_${slug}_${if (isEn) "CoverLetter" else "Lettre"}.pdf")

        pdfRenderer.renderBlocksToPdf(buildCvBlocks(profile, parsed, isEn), cvFile)
        pdfRenderer.renderBlocksToPdf(buildLetterBlocks(profile, parsed, isEn), clFile)
        jobDao.updateArtifacts(job.uid, JobStatus.PDF_READY, cvFile.absolutePath, clFile.absolutePath)
        return Result.success(cvFile to clFile)
    }

    private fun normalizeJobTitle(raw: String): String {
        var t = raw.replace(Regex("^\\[[A-Z0-9_-]+\\]\\s*"), "")
        t = t.replace(Regex("\\s*[\\(\\[\\-]?\\b(H\\s*/\\s*F(?:\\s*/\\s*X)?|F\\s*/\\s*H(?:\\s*/\\s*X)?|M\\s*/\\s*F|M\\s*/\\s*W|F\\s*/\\s*M)\\b[\\)\\]]?\\s*", RegexOption.IGNORE_CASE), " ")
        t = t.replace(Regex("\\s+[-–—/]\\s*$"), "").replace(Regex("\\s+"), " ").trim()
        return t.take(65).ifBlank { "Chef de Projet IA Senior" }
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
        add(PdfBlock.Header(profile.fullName, "${d.cv.headline}\n${profile.address}\n${profile.contactLine}", profile.availabilityBadge, "Paris, $dateStr"))
        add(PdfBlock.Section(if (isEn) "EXECUTIVE SUMMARY" else "PROFIL"))
        add(PdfBlock.Paragraph(d.cv.summary))
        val hl = d.cv.highlights.take(5).filter { it.isNotBlank() }.joinToString("  |  ")
        if (hl.isNotBlank()) add(PdfBlock.Paragraph(hl, boldPrefix = if (isEn) "Key ATS Expertise : " else "Expertises clés : "))

        add(PdfBlock.Section(if (isEn) "CORE SKILLS & TECHNOLOGIES" else "COMPÉTENCES CLÉS & ENVIRONNEMENT"))
        d.cv.skills_groups.take(6).filter { it.category.isNotBlank() && it.items.isNotBlank() }.forEach { add(PdfBlock.Bullet(it.category, it.items)) }

        add(PdfBlock.Section(if (isEn) "EXPERIENCE" else "EXPÉRIENCES PROFESSIONNELLES"))
        for (e in d.cv.experiences.take(5)) {
            add(PdfBlock.ExpHeader(e.role, e.company, e.period))
            e.bullets.take(4).filter { it.isNotBlank() }.forEach { add(PdfBlock.Bullet("", it)) }
        }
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
