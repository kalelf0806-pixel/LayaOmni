package com.bennoura.laya.core.storage

import android.content.Context
import android.net.Uri
import android.util.Xml
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.pdf.NativePdfRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

class LegacyImporter(
    private val context: Context,
    private val pdfRenderer: NativePdfRenderer,
    private val careerDao: CareerProfileDao,
    private val jobDao: JobDao
) {
    private fun enrichProfileFromCorpus(cur: CareerProfileEntity, text: String): CareerProfileEntity {
        val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("=") && !it.startsWith("-") && !it.equals("PROFIL & IDENTITÉ", true) }.take(12)
        val parsedName = lines.firstOrNull { !it.contains("@") && !it.contains("http") && it.length in 4..60 && it.none { c -> c.isDigit() } }?.removePrefix("Nom :")?.removePrefix("Identité :")?.trim().orEmpty()
        val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""").find(text.take(1500))?.value.orEmpty()
        val phone = Regex("""(?:\+33|0)[1-9](?:[\s.-]?\d{2}){4}""").find(text.take(1500))?.value.orEmpty()
        val contact = listOf(phone, email).filter { it.isNotBlank() }.joinToString(" | ")
        val addrLine = lines.firstOrNull { Regex("""\d{5}""").containsMatchIn(it) || it.startsWith("Adresse", true) || it.startsWith("Ville", true) || it.startsWith("Localisation", true) }?.substringAfter(":")?.trim().orEmpty()
        return cur.copy(
            fullName = cur.fullName.ifBlank { parsedName },
            contactLine = cur.contactLine.ifBlank { contact },
            address = cur.address.ifBlank { addrLine },
            corpusText = text.take(45_000),
            updatedAt = System.currentTimeMillis()
        )
    }

    suspend fun importCareerCorpusFromUri(uri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val cr = context.contentResolver
            val name = cr.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && idx >= 0) c.getString(idx) else ""
            }.orEmpty().lowercase()

            val extracted = cr.openInputStream(uri)?.use { stream ->
                when {
                    name.endsWith(".pdf") -> pdfRenderer.extractTextFromPdfStream(stream)
                    name.endsWith(".docx") -> extractDocxText(BufferedInputStream(stream))
                    else -> stream.bufferedReader(Charsets.UTF_8).readText()
                }
            }?.trim().orEmpty()

            if (extracted.length < 50) error("Fichier vide ou illisible.")
            val cur = careerDao.getProfile() ?: error("Profil carrière non initialisé.")
            careerDao.saveProfile(enrichProfileFromCorpus(cur, extracted))
            extracted.length
        }
    }

    suspend fun autoImportFromEmploiDirIfNeeded(emploiDir: File): Pair<Int, Boolean> = withContext(Dispatchers.IO) {
        var importedJobs = 0
        var importedCorpus = false
        val csvFile = File(emploiDir, "suivi_candidatures.csv")
        if (jobDao.getAllKnownUids().isEmpty() && csvFile.exists() && csvFile.canRead()) {
            importedJobs = parseAndInsertCsvLines(csvFile.readLines(Charsets.UTF_8))
        }
        val curProf = careerDao.getProfile()
        if (curProf != null && curProf.corpusText.startsWith("Importe ton Corpus_Carriere")) {
            val corpusFile = emploiDir.listFiles()?.firstOrNull { f ->
                f.isFile && f.name.contains("Corpus", ignoreCase = true) &&
                    (f.extension.equals("txt", true) || f.extension.equals("pdf", true))
            }
            if (corpusFile != null) {
                runCatching {
                    val txt = if (corpusFile.extension.equals("pdf", true)) {
                        corpusFile.inputStream().use { pdfRenderer.extractTextFromPdfStream(it) }
                    } else {
                        corpusFile.readText(Charsets.UTF_8)
                    }.trim()
                    if (txt.length >= 50) {
                        careerDao.saveProfile(enrichProfileFromCorpus(curProf, txt))
                        importedCorpus = true
                    }
                }
            }
        }
        importedJobs to importedCorpus
    }

    private suspend fun parseAndInsertCsvLines(lines: List<String>): Int {
        val imported = mutableListOf<JobEntity>()
        for (raw in lines) {
            val clean = raw.removePrefix("\uFEFF").trim()
            if (clean.isBlank() || clean.startsWith("UID;")) continue
            val cols = clean.split(';')
            if (cols.size < 7) continue
            val uid = cols[0].trim().ifBlank { sha16(cols.getOrElse(5) { clean }) }
            val score = cols[2].trim().toIntOrNull() ?: 8
            val title = cols[3].trim()
            val statusStr = cols[6].trim().uppercase()
            val status = when {
                "ENTRETIEN" in statusStr -> JobStatus.INTERVIEW
                "ACCUSE" in statusStr -> JobStatus.ACK_RECEIVED
                "REFUS" in statusStr -> JobStatus.REJECTED
                "IGNORE" in statusStr -> JobStatus.IGNORED
                else -> JobStatus.APPLIED
            }
            if (title.isNotBlank()) {
                imported += JobEntity(uid, "csv_import", title, cols[4].trim(), "Paris", cols[5].trim(), "", "", score, status, appliedAt = System.currentTimeMillis())
            }
        }
        if (imported.isNotEmpty()) jobDao.insertNewJobs(imported)
        return imported.size
    }

    suspend fun importCandidaturesCsvFromUri(uri: Uri): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val lines = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readLines().orEmpty()
            parseAndInsertCsvLines(lines)
        }
    }

    private fun extractDocxText(input: BufferedInputStream): String {
        val sb = StringBuilder()
        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val parser = Xml.newPullParser().apply { setInput(zis, "UTF-8") }
                    var ev = parser.eventType
                    while (ev != XmlPullParser.END_DOCUMENT) {
                        if (ev == XmlPullParser.START_TAG && parser.name == "t") sb.append(parser.nextText())
                        else if (ev == XmlPullParser.END_TAG && parser.name == "p") sb.append('\n')
                        ev = parser.next()
                    }
                    break
                }
                entry = zis.nextEntry
            }
        }
        return sb.toString().replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun sha16(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
}
