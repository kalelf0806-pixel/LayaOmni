package com.bennoura.laya.skills.career

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.pdf.NativePdfRenderer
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

        val prompt = """
Expert recrutement technique, ATS et rédaction executive. Détecte la langue de l'offre (FR ou EN) et rédige tout dans cette langue.
Règles strictes :
- Appuie-toi UNIQUEMENT sur les faits, expériences, diplômes et certifications du CORPUS CARRIÈRE ci-dessous. N'invente rien.
- Ne cite JAMAIS un job board (Free-Work, HelloWork, Arbeitnow, France Travail, LinkedIn) comme entreprise recruteuse.
- Inclus 4 expériences pertinentes dans cv.experiences (2 à 3 réalisations concrètes chacune) pour tenir sur 1 page A4.
- Réponds STRICTEMENT en JSON valide :
{
  "lang": "FR ou EN", "company": "", "role": "Intitulé court sans H/F", "subject": "Objet",
  "salutation": "Formule d'appel", "opening": "Accroche",
  "tech_paragraph": "Expertise technique", "leadership_paragraph": "Gouvernance et pilotage",
  "bullets": [{"lead": "Point clé", "detail": "Preuve issue du corpus"}],
  "closing": "Conclusion", "signoff": "Politesse",
  "cv": {
    "headline": "Intitulé identique à role", "summary": "Synthèse 3-4 lignes",
    "highlights": ["Atout 1", "Atout 2", "Atout 3", "Atout 4"],
    "experiences": [{"role": "", "company": "", "period": "", "bullets": ["", ""]}],
    "skills_groups": [{"category": "", "items": ""}], "education": ["", ""], "languages": ""
  }
}
CORPUS CARRIÈRE : ${profile.corpusText}
OFFRE : Titre=${job.title} | Entreprise=${job.company} | Lieu=${job.location}
${job.summary}
""".trimIndent()

        val mode = if (job.score >= 12) AiMode.HIGH_QUALITY else AiMode.FAST_ECONOMY
        val aiRes = aiRouter.generate(prompt, mode = mode, jsonOutput = true, temperature = 0.25).getOrElse { return Result.failure(it) }
        val parsed = runCatching { json.decodeFromString<GeneratedApplicationJson>(aiRes.text) }
            .getOrElse { return Result.failure(IllegalStateException("JSON invalide : ${it.message}")) }

        val slug = (parsed.role.ifBlank { job.title }).replace(Regex("[^A-Za-zÀ-ÿ0-9]+"), "_").trim('_').take(48)
        val outDir = File(storageGuard.applicationsDir, job.uid).apply { mkdirs() }
        val isEn = parsed.lang.equals("EN", ignoreCase = true)
        val cvFile = File(outDir, "Ali_Bennoura_${slug}_${if (isEn) "Resume" else "CV"}.pdf")
        val clFile = File(outDir, "Ali_Bennoura_${slug}_${if (isEn) "CoverLetter" else "Lettre"}.pdf")

        pdfRenderer.renderHtmlToA4Pdf(buildCvHtml(profile.fullName, profile.address, profile.contactLine, profile.availabilityBadge, parsed, isEn), cvFile)
        pdfRenderer.renderHtmlToA4Pdf(buildLetterHtml(profile.fullName, profile.address, profile.contactLine, profile.availabilityBadge, parsed, isEn), clFile)
        jobDao.updateArtifacts(job.uid, JobStatus.PDF_READY, cvFile.absolutePath, clFile.absolutePath)
        return Result.success(cvFile to clFile)
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun buildCvHtml(name: String, addr: String, contact: String, badge: String, d: GeneratedApplicationJson, isEn: Boolean): String {
        val dateStr = SimpleDateFormat(if (isEn) "MMMM dd, yyyy" else "dd/MM/yyyy", if (isEn) Locale.ENGLISH else Locale.FRENCH).format(Date())
        val exps = d.cv.experiences.take(5).joinToString("") { e ->
            "<div class='exp'><div class='row'><b>${esc(e.role)}</b> | <span class='muted'>${esc(e.company)}</span><span class='right muted'>${esc(e.period)}</span></div><ul>${e.bullets.joinToString("") { "<li>${esc(it)}</li>" }}</ul></div>"
        }
        val skills = d.cv.skills_groups.take(6).joinToString("") { "<li><b>${esc(it.category)} :</b> ${esc(it.items)}</li>" }
        val edu = d.cv.education.take(4).joinToString("") { "<li>${esc(it)}</li>" }
        val hl = d.cv.highlights.take(5).joinToString(" | ") { esc(it) }
        return """<!DOCTYPE html><html><head><meta charset="utf-8"><style>
        body{font-family:sans-serif;font-size:10.5px;line-height:1.32;color:#1f2937;margin:22px 26px;}
        .hdr{display:flex;justify-content:space-between;align-items:flex-start;margin-bottom:8px;}
        h1{margin:0;color:#143468;font-size:20px;} .role{font-weight:700;color:#4b5563;font-size:12px;margin:2px 0;}
        .muted{color:#4b5563;font-size:9.5px;} .badge{color:#143468;font-weight:700;font-size:9.5px;text-align:right;}
        .sec{color:#143468;font-weight:700;font-size:10.5px;border-bottom:1.2px solid #143468;margin:8px 0 4px 0;padding-bottom:1px;text-transform:uppercase;}
        .row{display:flex;justify-content:space-between;} .right{margin-left:auto;}
        ul{margin:2px 0 4px 16px;padding:0;} li{margin-bottom:1.5px;} .hl{color:#143468;font-weight:700;font-size:9.5px;margin-top:3px;}
        </style></head><body>
        <div class="hdr"><div><h1>${esc(name)}</h1><div class="role">${esc(d.cv.headline.ifBlank { d.role })}</div><div class="muted">${esc(addr)}<br>${esc(contact)}</div></div>
        <div class="badge">${esc(badge)}<br><span class="muted">Paris, $dateStr</span></div></div>
        <div class="sec">${if (isEn) "EXECUTIVE SUMMARY" else "PROFIL"}</div><div>${esc(d.cv.summary)}</div>
        ${if (hl.isNotBlank()) "<div class='hl'>$hl</div>" else ""}
        <div class="sec">${if (isEn) "EXPERIENCE" else "EXPÉRIENCES PROFESSIONNELLES"}</div>$exps
        <div class="sec">${if (isEn) "CORE SKILLS" else "COMPÉTENCES CLÉS"}</div><ul>$skills</ul>
        <div class="sec">${if (isEn) "EDUCATION & CERTIFICATIONS" else "FORMATION & CERTIFICATIONS"}</div><ul>$edu</ul>
        ${if (d.cv.languages.isNotBlank()) "<div class='sec'>${if (isEn) "LANGUAGES" else "LANGUES"}</div><div>${esc(d.cv.languages)}</div>" else ""}
        </body></html>""".trimIndent()
    }

    private fun buildLetterHtml(name: String, addr: String, contact: String, badge: String, d: GeneratedApplicationJson, isEn: Boolean): String {
        val dateStr = SimpleDateFormat(if (isEn) "MMMM dd, yyyy" else "dd/MM/yyyy", if (isEn) Locale.ENGLISH else Locale.FRENCH).format(Date())
        val bullets = d.bullets.take(4).joinToString("") { "<li><b>${esc(it.lead)}:</b> ${esc(it.detail)}</li>" }
        val cleanCompany = if (Regex("^(free[- ]?work|hello[- ]?work|arbeitnow|france\\s*travail|linkedin)$", RegexOption.IGNORE_CASE).matches(d.company.trim())) "" else d.company.trim()
        return """<!DOCTYPE html><html><head><meta charset="utf-8"><style>
        body{font-family:sans-serif;font-size:11.5px;line-height:1.45;color:#1f2937;margin:34px 40px;}
        .hdr{display:flex;justify-content:space-between;border-bottom:1.5px solid #143468;padding-bottom:10px;margin-bottom:14px;}
        h1{margin:0;color:#143468;font-size:20px;} .muted{color:#4b5563;font-size:10px;}
        .subj{background:#f3f6fb;color:#143468;font-weight:700;padding:8px 10px;margin-bottom:14px;border-left:3px solid #143468;}
        p{margin:0 0 10px 0;} ul{margin:4px 0 12px 18px;padding:0;} li{margin-bottom:4px;}
        </style></head><body>
        <div class="hdr"><div><h1>${esc(name)}</h1><div class="muted">${esc(addr)}<br>${esc(contact)}</div></div>
        <div style="text-align:right;"><b style="color:#143468;font-size:10.5px;">${esc(badge)}</b><br><span class="muted">Paris, $dateStr</span>${if (cleanCompany.isNotBlank()) "<br><b style='color:#143468;'>${esc(cleanCompany)}</b>" else ""}</div></div>
        <div class="subj">${esc(d.subject)}</div><p>${esc(d.salutation)}</p><p>${esc(d.opening)}</p><p>${esc(d.tech_paragraph)}</p><p>${esc(d.leadership_paragraph)}</p>
        <p><b style="color:#143468;">${if (isEn) "Key highlights:" else "Apports clés :"}</b></p><ul>$bullets</ul>
        <p>${esc(d.closing)}</p><p>${esc(d.signoff)}</p><p style="margin-top:18px;"><b style="color:#143468;">${esc(name)}</b></p>
        </body></html>""".trimIndent()
    }
}
