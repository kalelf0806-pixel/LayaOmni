package com.bennoura.laya.skills.nativeimpl

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import android.provider.OpenableColumns
import com.bennoura.laya.core.pdf.NativePdfRenderer
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ZipExtractionSummary(
    val archiveName: String,
    val destDir: File,
    val extractedFiles: List<File>,
    val extractedDocsText: List<Pair<String, String>>
)

class ZipArchiveNativeSkill(
    private val context: Context,
    private val pdfRenderer: NativePdfRenderer
) : NativeSkill {
    override val id = "zip_extractor"

    private val readableExts = setOf(
        "txt", "md", "kt", "java", "py", "c", "cpp", "h", "hpp", "rs", "go",
        "js", "ts", "json", "csv", "xml", "yaml", "yml", "sql", "sh", "toml", "gradle", "kts"
    )

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val raw = input.trim()
        val low = raw.lowercase()
        val unzippedRoot = ctx.storageGuard.unzippedDir

        if (raw.isBlank() || low in setOf("lister", "list", "archives")) {
            val dirs = unzippedRoot.listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.lastModified() }.orEmpty()
            val body = if (dirs.isEmpty()) {
                "Aucune archive décompressée dans `Download/LayaOmni/Unzipped/`.\n\n**Utilisation :**\n- Partage un `.zip` vers LayaOmni depuis n'importe quelle app.\n- Donne le chemin d'un `.zip` pour l'extraire, ou d'un dossier pour le compresser."
            } else {
                dirs.joinToString("\n") { d ->
                    val cnt = d.walkTopDown().filter { it.isFile }.count()
                    "📦 `Unzipped/${d.name}/` ($cnt fichier(s))"
                }
            }
            return@withContext SkillResult.Markdown("Dézippeur Natif (0-Token)", body, "java.util.zip natif")
        }

        if (raw.startsWith("content://") || raw.startsWith("file://")) {
            return@withContext extractFromUri(raw.toUri(), unzippedRoot).fold(
                onSuccess = { sum -> formatSummaryResult(sum) },
                onFailure = { SkillResult.Error("Erreur décompression URI : ${it.message}") }
            )
        }

        // ZÉRO mot-clé (2026-12-09) : plus de dispatch « compresse » /
        // « dézippe » par préfixe. L'opération est décidée par la NATURE
        // du chemin (cleanArg de la décision sémantique) : un dossier (ou
        // un fichier non-.zip) est compressé, un fichier .zip est extrait.
        val pathCandidate = raw
            .replace("Download/LayaOmni/", "")
            .replace("LayaOmni/", "")
            .trim().trim('/')
        val rootCan = ctx.storageGuard.rootDir().canonicalFile
        val direct = File(rootCan, pathCandidate).canonicalFile
        if (direct.exists() && direct.path.startsWith(rootCan.path) && (direct.isDirectory || !direct.extension.equals("zip", true))) {
            val outZip: File = File(unzippedRoot, "${direct.name}_${System.currentTimeMillis() / 1000}.zip")
            return@withContext runCatching {
                compressPathToZip(direct, outZip)
                SkillResult.Files("Archive ZIP créée", "Archive créée dans `Download/LayaOmni/Unzipped/${outZip.name}`.", listOf(outZip.absolutePath))
            }.getOrElse { SkillResult.Error("Erreur compression : ${it.message}") }
        }

        val f = resolveArchiveFile(ctx, pathCandidate)
            ?: return@withContext SkillResult.Error("Archive .zip introuvable : $pathCandidate")

        runCatching {
            FileInputStream(f).use { fis ->
                extractStreamToDir(fis, f.nameWithoutExtension, unzippedRoot)
            }
        }.fold(
            onSuccess = { sum -> formatSummaryResult(sum) },
            onFailure = { SkillResult.Error("Erreur décompression ${f.name} : ${it.message}") }
        )
    }

    suspend fun extractFromUri(uri: Uri, unzippedRoot: File): Result<ZipExtractionSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val cr = context.contentResolver
            val name = cr.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "archive_${System.currentTimeMillis() / 1000}"
            val archiveBase = name.substringBeforeLast('.').ifBlank { "archive" }
            cr.openInputStream(uri)?.use { inp ->
                extractStreamToDir(inp, archiveBase, unzippedRoot)
            } ?: error("Impossible d'ouvrir le flux ZIP.")
        }
    }

    private suspend fun extractStreamToDir(input: InputStream, archiveBaseName: String, unzippedRoot: File): ZipExtractionSummary {
        val safeFolder = archiveBaseName.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifBlank { "archive" }
        val destDir = File(unzippedRoot, safeFolder).apply { mkdirs() }
        val destCan = destDir.canonicalFile
        val extracted = mutableListOf<File>()
        val docsText = mutableListOf<Pair<String, String>>()
        val buf = ByteArray(8192)
        var totalUncompressed = 0L
        val maxTotalBytes = 150_000_000L

        ZipInputStream(BufferedInputStream(input)).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                val outFile = File(destCan, entry.name).canonicalFile
                // Protection stricte anti-Zip Slip
                require(outFile.path == destCan.path || outFile.path.startsWith(destCan.path + File.separator)) {
                    "Entrée ZIP dangereuse bloquée (Zip Slip) : ${entry.name}"
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        var n: Int
                        while (zis.read(buf).also { n = it } > 0) {
                            totalUncompressed += n
                            require(totalUncompressed <= maxTotalBytes) { "Archive trop volumineuse (> 150 Mo décompressés)." }
                            fos.write(buf, 0, n)
                        }
                    }
                    extracted += outFile
                    val ext = outFile.extension.lowercase()
                    if (docsText.size < 25) {
                        when {
                            ext == "pdf" -> runCatching {
                                outFile.inputStream().use { pdfRenderer.extractTextFromPdfStream(it) }
                            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { txt ->
                                docsText += outFile.relativeTo(destCan).path to txt.take(12_000)
                            }
                            ext in readableExts && outFile.length() <= 1_500_000L -> runCatching {
                                outFile.readText(Charsets.UTF_8)
                            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { txt ->
                                docsText += outFile.relativeTo(destCan).path to txt.take(12_000)
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return ZipExtractionSummary(safeFolder, destCan, extracted, docsText)
    }

    private fun compressPathToZip(src: File, outZip: File) {
        outZip.parentFile?.mkdirs()
        val baseParent = src.parentFile ?: src
        ZipOutputStream(FileOutputStream(outZip)).use { zos ->
            src.walkTopDown().filter { it.isFile }.forEach { file ->
                val rel = file.relativeTo(baseParent).path.replace(File.separatorChar, '/')
                zos.putNextEntry(ZipEntry(rel))
                file.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    private fun resolveArchiveFile(ctx: SkillContext, candidate: String): File? {
        val direct = File(candidate)
        if (direct.isFile) return direct
        val inRoot = File(ctx.storageGuard.rootDir(), candidate.removePrefix("LayaOmni/").trimStart('/'))
        if (inRoot.isFile) return inRoot
        return ctx.storageGuard.rootDir().walkTopDown().firstOrNull {
            it.isFile && it.extension.equals("zip", true) && candidate.lowercase() in it.name.lowercase()
        }
    }

    private fun formatSummaryResult(sum: ZipExtractionSummary): SkillResult {
        val listing = sum.extractedFiles.take(30).joinToString("\n") { f ->
            "- `Unzipped/${sum.archiveName}/${f.relativeTo(sum.destDir).path}` (${f.length() / 1024} Ko)"
        }
        val extra = if (sum.extractedFiles.size > 30) "\n... (+${sum.extractedFiles.size - 30} autre(s))" else ""
        val docsNote = if (sum.extractedDocsText.isNotEmpty()) {
            "\n\n📄 **${sum.extractedDocsText.size} document(s) texte/code/PDF détecté(s)** :\n" +
                sum.extractedDocsText.take(10).joinToString("\n") { "• `${it.first}` (${it.second.length} car.)" }
        } else ""
        return SkillResult.Markdown(
            "Archive décompressée : ${sum.archiveName}",
            "✅ **${sum.extractedFiles.size} fichier(s)** extraits dans `Download/LayaOmni/Unzipped/${sum.archiveName}/` :\n$listing$extra$docsNote",
            "java.util.zip natif (0-Token)"
        )
    }
}
