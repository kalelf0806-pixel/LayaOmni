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
Détecte la langue de l'OFFRE (FR ou EN) et rédige tout sans aucune faute d'orthographe, de grammaire ou de typographie dans cette langue.

RÈGLES ATS & VÉRACITÉ STRICTES :
1. Appuie-toi UNIQUEMENT sur le CORPUS CARRIÈRE et les INFORMATIONS CANDIDAT. N'invente aucune expérience, entreprise, diplôme ou certification absents du corpus.
2. "role" et "cv.headline" DOIVENT être EXACTEMENT "$targetRole".
3. Adapte précisément la lettre et le CV à l'ENTREPRISE ("${job.company}"), au LIEU ("${job.location}"), au POSTE ("$targetRole") et aux EXIGENCES de l'OFFRE : réutilise les mots-clés exacts de l'OFFRE (présents dans le corpus) dans "cv.summary", "cv.highlights", "cv.skills_groups", "cv.experiences" et la lettre.
4. Lettre de motivation :
   - "salutation" : "Madame, Monsieur," (FR) ou "Dear Hiring Manager," (EN).
   - "opening" : accroche personnalisée mentionnant l'entreprise et le poste exact.
   - "tech_paragraph" & "leadership_paragraph" : relient directement les réalisations vérifiables du corpus aux besoins de la fiche de poste.
   - "bullets" : exactement 4 apports clés ("lead" court sans ":" final, "detail" chiffré/concret).
   - "closing" : phrase de disponibilité et proposition d'entretien.
   - "signoff" : uniquement la formule de politesse ("Bien cordialement," en FR ou "Sincerely," en EN) SANS répéter le nom du candidat. Ne cite jamais un job board.
5. CV :
   - 4 expériences pertinentes dans "cv.experiences" (3 réalisations percutantes chacune, alignées sur l'offre).
   - Dans "cv.education", inclus fidèlement les diplômes et certifications présents dans le CORPUS CARRIÈRE (ex: Master 2, ITIL, PSM I, etc., uniquement ceux présents dans le corpus).
   - Garde les sigles propres (Python, IA, SQL, MLOps, ITIL, PSM I, CI/CD, RAG, RQTH).
6. Réponds STRICTEMENT en JSON valide (guillemets doubles partout, aucune virgule en trop).

Schéma JSON :
{"lang":"FR","company":"","role":"$targetRole","subject":"Candidature au poste de $targetRole","salutation":"Madame, Monsieur,","opening":"","tech_paragraph":"","leadership_paragraph":"","bullets":[{"lead":"","detail":""}],"closing":"","signoff":"Bien cordialement,","cv":{"headline":"$targetRole","summary":"","highlights":["","","",""],"experiences":[{"role":"","company":"","period":"","bullets":["","",""]}],"skills_groups":[{"category":"","items":""}],"education":[""],"languages":""}}

INFORMATIONS CANDIDAT :
Nom : ${profile.fullName}
Coordonnées : ${profile.contactLine} | ${profile.address}
Statut / Mobilité : ${profile.availabilityBadge}

CORPUS CARRIÈRE :
${profile.corpusText}

OFFRE :
Poste exact : $targetRole | Entreprise : ${job.company} | Lieu : ${job.location}
Mots-clés : ${job.matchedKeywords}
${job.summary}
""".trimIndent()

        var parsedRaw: GeneratedApplicationJson? = null
        var lastErr: Throwable? = null
        for (attempt in 1..2) {
            val aiRes = aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.1, allowLocalFallback = false)
            if (aiRes.isFailure) return Result.failure(aiRes.exceptionOrNull()!!)
            val text = aiRes.getOrThrow().text
            val rawJson = text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
            val dec = runCatching { json.decodeFromString<GeneratedApplicationJson>(rawJson) }
            if (dec.isSuccess) { parsedRaw = dec.getOrThrow(); break }
            lastErr = dec.exceptionOrNull()
        }
        val base = parsedRaw ?: return Result.failure(IllegalStateException("JSON invalide : ${lastErr?.message}"))

        val cleanCompany = listOf(base.company, job.company).firstOrNull { c ->
            c.isNotBlank() && !Regex("^(free[- ]?work|hello[- ]?work|arbeitnow|france\\s*travail|linkedin|super\\s*recruteur)$", RegexOption.IGNORE_CASE).matches(c.trim())
        }.orEmpty().trim()

        val isEn = base.lang.equals("EN", ignoreCase = true)
        val parsed = sanitizeApplication(base, cleanCompany, targetRole, isEn)

        val slugRole = targetRole.replace(Regex("[^A-Za-zÀ-ÿ0-9]+"), "_").trim('_').take(36).ifBlank { "Poste" }
        val slugComp = cleanCompany.replace(Regex("[^A-Za-zÀ-ÿ0-9]+"), "_").trim('_').take(20)
        val folderName = listOf(slugRole, slugComp, job.uid.take(6)).filter { it.isNotBlank() }.joinToString("_")
        val outDir = File(storageGuard.candidaturesDir, folderName).apply { mkdirs() }

        val slugUser = profile.fullName.replace(Regex("[^A-Za-zÀ-ÿ0-9]+"), "_").trim('_').ifBlank { "Candidat" }
        val cvFile = File(outDir, "${slugUser}_${slugRole}_${if (isEn) "Resume" else "CV"}.pdf")
        val clFile = File(outDir, "${slugUser}_${slugRole}_${if (isEn) "CoverLetter" else "Lettre"}.pdf")

        pdfRenderer.renderBlocksToPdf(buildCvBlocks(profile, parsed, isEn), cvFile)
        pdfRenderer.renderBlocksToPdf(buildLetterBlocks(profile, job, parsed, isEn), clFile)
        jobDao.updateArtifacts(job.uid, JobStatus.PDF_READY, cvFile.absolutePath, clFile.absolutePath)
        return Result.success(cvFile to clFile)
    }

    private fun sanitizeApplication(d: GeneratedApplicationJson, cleanCompany: String, targetRole: String, isEn: Boolean): GeneratedApplicationJson {
        return d.copy(
            company = cleanCompany,
            role = targetRole,
            subject = cleanTypo(d.subject).ifBlank {
                if (isEn) "Application for $targetRole" else formatCandidatureSubject(targetRole)
            },
            salutation = cleanTypo(d.salutation).ifBlank {
                if (isEn) "Dear Hiring Manager," else "Madame, Monsieur,"
            }.let { if (it.endsWith(",") || it.endsWith(":")) it else "$it," },
            opening = cleanTypo(d.opening),
            tech_paragraph = cleanTypo(d.tech_paragraph),
            leadership_paragraph = cleanTypo(d.leadership_paragraph),
            bullets = d.bullets.map { b ->
                LetterBullet(
                    lead = cleanTypo(b.lead).trimEnd(':', ';', '-', ' '),
                    detail = cleanTypo(b.detail)
                )
            },
            closing = cleanTypo(d.closing).ifBlank {
                if (isEn) "I would welcome the opportunity to discuss how my experience can contribute to your team."
                else "Je me tiens à votre entière disposition pour un entretien afin d'échanger sur ma contribution à vos projets."
            },
            signoff = cleanTypo(d.signoff),
            cv = d.cv.copy(
                headline = targetRole,
                summary = cleanTypo(d.cv.summary),
                highlights = d.cv.highlights.map { cleanTypo(it) },
                experiences = d.cv.experiences.map { e ->
                    e.copy(
                        role = cleanTypo(e.role),
                        company = cleanTypo(e.company),
                        period = cleanTypo(e.period),
                        bullets = e.bullets.map { cleanTypo(it) }
                    )
                },
                skills_groups = d.cv.skills_groups.map { g ->
                    g.copy(category = cleanTypo(g.category).trimEnd(':', ' '), items = cleanTypo(g.items))
                },
                education = d.cv.education.map { cleanTypo(it) },
                languages = cleanTypo(d.cv.languages)
            )
        )
    }

    private fun formatCandidatureSubject(role: String): String {
        val startsVowel = Regex("^[AEIOUYHÉÈÊÀÂÎÏÔÙÛaeiouyh]").containsMatchIn(role.trim())
        return if (startsVowel) "Candidature au poste d'${role.trim()}" else "Candidature au poste de ${role.trim()}"
    }

    private fun cleanTypo(raw: String): String {
        var s = raw
            .replace(Regex("\\s{2,}"), " ")
            .replace(Regex("\\s+([,;\\.])"), "$1")
            .replace(Regex(":\\s*:"), ":")
            .trim()
        val acronyms = mapOf(
            Regex("\\bitil\\b", RegexOption.IGNORE_CASE) to "ITIL",
            Regex("\\bpsm\\s*[1i]\\b", RegexOption.IGNORE_CASE) to "PSM I",
            Regex("\\bsql\\b", RegexOption.IGNORE_CASE) to "SQL",
            Regex("\\bmlops\\b", RegexOption.IGNORE_CASE) to "MLOps",
            Regex("\\bci/cd\\b", RegexOption.IGNORE_CASE) to "CI/CD",
            Regex("\\brqth\\b", RegexOption.IGNORE_CASE) to "RQTH",
            Regex("\\bia\\b", RegexOption.IGNORE_CASE) to "IA"
        )
        for ((rx, rep) in acronyms) s = rx.replace(s, rep)
        return s
    }

    private fun normalizeJobTitle(raw: String): String {
        var t = raw.replace(Regex("^\\[[A-Z0-9_-]+\\]\\s*"), "")
        t = t.replace(Regex("\\s*[\\(\\[\\-]?\\b(H\\s*/\\s*F(?:\\s*/\\s*X)?|F\\s*/\\s*H(?:\\s*/\\s*X)?|M\\s*/\\s*F|M\\s*/\\s*W|F\\s*/\\s*M)\\b[\\)\\]]?\\s*", RegexOption.IGNORE_CASE), " ")
        t = t.replace(Regex("\\(\\s*e\\s*\\)", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("Super recruteur", RegexOption.IGNORE_CASE), "")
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
        add(PdfBlock.Header(profile.fullName, d.cv.headline, "${profile.address}\n${profile.contactLine}", profile.availabilityBadge, val city = profile.address.substringAfterLast(',').trim().ifBlank { "" }; if (city.isNotBlank()) "$city, $dateStr" else dateStr))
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
        d.cv.education.take(5).filter { it.isNotBlank() }.forEach { add(PdfBlock.Bullet("", it)) }
        if (d.cv.languages.isNotBlank()) { add(PdfBlock.Section(if (isEn) "LANGUAGES" else "LANGUES")); add(PdfBlock.Paragraph(d.cv.languages)) }
    }

    private fun buildLetterBlocks(profile: CareerProfileEntity, job: JobEntity, d: GeneratedApplicationJson, isEn: Boolean): List<PdfBlock> = buildList {
        val dateStr = SimpleDateFormat(if (isEn) "MMMM dd, yyyy" else "dd/MM/yyyy", if (isEn) Locale.ENGLISH else Locale.FRENCH).format(Date())
        val rightDest = buildString {
            val city = profile.address.substringAfterLast(',').trim(); if (city.isNotBlank()) append("$city, "); append(dateStr)
            if (d.company.isNotBlank()) {
                append("\n").append(d.company)
                if (job.location.isNotBlank() && !d.company.contains(job.location, ignoreCase = true)) {
                    append(" — ").append(job.location.take(28))
                }
            }
        }
        add(PdfBlock.Header(profile.fullName, "", "${profile.address}\n${profile.contactLine}", profile.availabilityBadge, rightDest))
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

        val rawSign = d.signoff
            .replace(profile.fullName, "", ignoreCase = true)
            .replace(Regex("^[-–—,:\\s]+"), "")
            .trim()
        val finalSignoff = when {
            rawSign.isBlank() -> if (isEn) "Sincerely," else "Bien cordialement,"
            rawSign.endsWith(",") || rawSign.endsWith(".") -> rawSign
            else -> "$rawSign,"
        }
        add(PdfBlock.Paragraph(finalSignoff))
        add(PdfBlock.Paragraph("", boldPrefix = profile.fullName))
    }
}
