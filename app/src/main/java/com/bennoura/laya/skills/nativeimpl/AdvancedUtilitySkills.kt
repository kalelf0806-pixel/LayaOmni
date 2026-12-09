package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.pdf.NativePdfRenderer
import com.bennoura.laya.skills.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import kotlin.math.*

/**
 * 1. Calculateur Scientifique & Ingenieur deterministe (0 token, 0 RAM)
 */
class MathCalcNativeSkill : NativeSkill {
    override val id = "math_calc"

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val raw = input.trim()
        if (raw.isBlank()) {
            return SkillResult.Markdown(
                "Calculateur Ingénieur (0-Token)",
                "Exemples :\n- `sqrt(144) + 2^10 * sin(pi/6)`\n- `0xFF` ou `255 en hex bin`\n- `convertis 20 dBm en mW`\n- `convertis 100 Mbps en Mo/s`\n- `stats 12 15 18 22 30`"
            )
        }
        val low = raw.lowercase()
        return runCatching {
            when {
                low.startsWith("stats ") || low.startsWith("stat ") -> handleStats(raw.substringAfter(" "))
                "convert" in low || " en " in low || " to " in low -> handleConversion(raw)
                Regex("^0x[0-9a-f]+$", RegexOption.IGNORE_CASE).matches(raw) -> {
                    val v = raw.drop(2).toLong(16)
                    SkillResult.Markdown("Conversion Base", "- **Hex** : `$raw`\n- **Décimal** : `$v`\n- **Binaire** : `0b${v.toString(2)}`")
                }
                Regex("^0b[01]+$", RegexOption.IGNORE_CASE).matches(raw) -> {
                    val v = raw.drop(2).toLong(2)
                    SkillResult.Markdown("Conversion Base", "- **Binaire** : `$raw`\n- **Décimal** : `$v`\n- **Hex** : `0x${v.toString(16).uppercase()}`")
                }
                else -> {
                    val cleanExpr = raw.replace(Regex("^(calc|calcule|calculer|=)\\s*", RegexOption.IGNORE_CASE), "")
                        .replace("×", "*").replace("÷", "/").replace(",", ".")
                    val res = evalExpr(cleanExpr)
                    val formatted = if (abs(res - res.roundToLong()) < 1e-9 && abs(res) < 1e15) {
                        val lv = res.roundToLong()
                        val baseNote = if (lv in 0..1_000_000L) "\n- **Hex** : `0x${lv.toString(16).uppercase()}` | **Bin** : `0b${lv.toString(2)}`" else ""
                        "- **Expression** : `$cleanExpr`\n- **Résultat exact** : **$lv**$baseNote"
                    } else {
                        "- **Expression** : `$cleanExpr`\n- **Résultat** : **${String.format(Locale.US, "%.8g", res)}**"
                    }
                    SkillResult.Markdown("Calculateur Ingénieur (0-Token)", formatted, "Moteur Kotlin déterministe")
                }
            }
        }.getOrElse { SkillResult.Error("Calcul impossible : ${it.message}") }
    }

    private fun handleStats(numsRaw: String): SkillResult {
        val nums = Regex("""-?\d+(?:[.,]\d+)?""").findAll(numsRaw)
            .mapNotNull { it.value.replace(",", ".").toDoubleOrNull() }.toList().sorted()
        if (nums.isEmpty()) return SkillResult.Error("Aucun nombre détecté pour les statistiques.")
        val n = nums.size
        val sum = nums.sum()
        val mean = sum / n
        val med = if (n % 2 == 1) nums[n / 2] else (nums[n / 2 - 1] + nums[n / 2]) / 2.0
        val variance = nums.sumOf { (it - mean).pow(2) } / n
        val std = sqrt(variance)
        return SkillResult.Markdown(
            "Statistiques ($n valeurs)",
            "- **Min / Max** : ${nums.first()} / ${nums.last()}\n- **Somme** : ${"%.4g".format(sum)}\n- **Moyenne** : ${"%.6g".format(mean)}\n- **Médiane** : ${"%.6g".format(med)}\n- **Écart-type (σ)** : ${"%.6g".format(std)}",
            "Moteur Kotlin déterministe"
        )
    }

    private fun handleConversion(raw: String): SkillResult {
        val m = Regex("""(-?\d+(?:[.,]\d+)?)\s*([a-zA-Z°/%]+)\s+(?:en|to|->|vers)\s+([a-zA-Z°/%]+)""", RegexOption.IGNORE_CASE)
            .find(raw) ?: error("Format attendu : '<valeur> <unité1> en <unité2>'")
        val v = m.groupValues[1].replace(",", ".").toDouble()
        val u1 = m.groupValues[2].lowercase()
        val u2 = m.groupValues[3].lowercase()
        val out = convertUnits(v, u1, u2)
        return SkillResult.Markdown("Conversion ($u1 → $u2)", "**$v $u1** = **$out $u2**", "Moteur Kotlin déterministe")
    }

    private fun convertUnits(v: Double, u1: String, u2: String): String {
        val fmt: (Double) -> String = { String.format(Locale.US, "%.6g", it) }
        return when (u1 to u2) {
            "dbm" to "mw" -> fmt(10.0.pow(v / 10.0))
            "mw" to "dbm" -> fmt(10.0 * log10(v))
            "dbm" to "w" -> fmt(10.0.pow((v - 30.0) / 10.0))
            "w" to "dbm" -> fmt(10.0 * log10(v * 1000.0))
            "bar" to "pa" -> fmt(v * 100_000.0)
            "pa" to "bar" -> fmt(v / 100_000.0)
            "bar" to "psi" -> fmt(v * 14.50377)
            "psi" to "bar" -> fmt(v / 14.50377)
            "deg" to "rad" -> fmt(Math.toRadians(v))
            "rad" to "deg" -> fmt(Math.toDegrees(v))
            "c" to "f", "°c" to "°f" -> fmt(v * 9.0 / 5.0 + 32.0)
            "f" to "c", "°f" to "°c" -> fmt((v - 32.0) * 5.0 / 9.0)
            "c" to "k", "°c" to "k" -> fmt(v + 273.15)
            "k" to "c", "k" to "°c" -> fmt(v - 273.15)
            "mbps" to "mo/s" -> fmt(v / 8.0)
            "mo/s" to "mbps" -> fmt(v * 8.0)
            "go" to "mo", "gb" to "mb" -> fmt(v * 1024.0)
            "mo" to "go", "mb" to "gb" -> fmt(v / 1024.0)
            "km/h" to "m/s" -> fmt(v / 3.6)
            "m/s" to "km/h" -> fmt(v * 3.6)
            else -> error("Conversion '$u1 -> $u2' non supportée.")
        }
    }

    private fun evalExpr(s: String): Double {
        var pos = -1; var ch = 0
        fun nextChar() { ch = if (++pos < s.length) s[pos].code else -1 }
        fun eat(charToEat: Int): Boolean {
            while (ch == ' '.code) nextChar()
            if (ch == charToEat) { nextChar(); return true }
            return false
        }
        val parser = object {
        fun parseExpression(): Double {
            var x = parseTerm()
            while (true) {
                x = when {
                    eat('+'.code) -> x + parseTerm()
                    eat('-'.code) -> x - parseTerm()
                    else -> return x
                }
            }
        }
        fun parseFactor(): Double {
            if (eat('+'.code)) return parseFactor()
            if (eat('-'.code)) return -parseFactor()
            var x: Double
            val startPos = pos
            if (eat('('.code)) {
                x = parseExpression()
                if (!eat(')'.code)) error("Parenthèse fermante manquante")
            } else if ((ch in '0'.code..'9'.code) || ch == '.'.code) {
                if (ch == '0'.code && pos + 1 < s.length && (s[pos + 1] == 'x' || s[pos + 1] == 'X')) {
                    nextChar(); nextChar()
                    val hStart = pos
                    while (ch in '0'.code..'9'.code || ch in 'a'.code..'f'.code || ch in 'A'.code..'F'.code) nextChar()
                    x = s.substring(hStart, pos).toLong(16).toDouble()
                } else {
                    while ((ch in '0'.code..'9'.code) || ch == '.'.code) nextChar()
                    x = s.substring(startPos, pos).toDouble()
                }
            } else if (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code) {
                while (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code || ch in '0'.code..'9'.code) nextChar()
                val func = s.substring(startPos, pos).lowercase()
                x = when (func) {
                    "pi" -> PI
                    "e" -> E
                    else -> {
                        val arg = parseFactor()
                        when (func) {
                            "sqrt" -> sqrt(arg)
                            "cbrt" -> cbrt(arg)
                            "abs" -> abs(arg)
                            "sin" -> sin(arg)
                            "cos" -> cos(arg)
                            "tan" -> tan(arg)
                            "asin" -> asin(arg)
                            "acos" -> acos(arg)
                            "atan" -> atan(arg)
                            "ln" -> ln(arg)
                            "log", "log10" -> log10(arg)
                            "log2" -> log2(arg)
                            "exp" -> exp(arg)
                            "floor" -> floor(arg)
                            "ceil" -> ceil(arg)
                            "round" -> round(arg)
                            else -> error("Fonction inconnue : $func")
                        }
                    }
                }
            } else error("Caractère inattendu : '${ch.toChar()}'")
            if (eat('^'.code)) x = x.pow(parseFactor())
            return x
        }
        fun parseTerm(): Double {
            var x = parseFactor()
            while (true) {
                x = when {
                    eat('*'.code) -> x * parseFactor()
                    eat('/'.code) -> x / parseFactor()
                    eat('%'.code) -> x % parseFactor()
                    else -> return x
                }
            }
        }
        }

        nextChar()
        val v = parser.parseExpression()
        if (pos < s.length) error("Symbole inattendu : '${ch.toChar()}'")
        return v
    }
}

/**
 * 2. Gestionnaire de fichiers STRICTEMENT sandboxe dans Download/LayaOmni/
 */
class FileVaultNativeSkill(private val pdfRenderer: NativePdfRenderer) : NativeSkill {
    override val id = "laya_files"
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    @Serializable
    private data class FileOpIntent(
        val op: String = "list", // list | find | find_file | find_dir | find_ext | read | write | append | rename | export_pdf
        val path: String = "",
        val newPath: String = "",
        val query: String = "",
        val content: String = "",
        val includeChat: Boolean = false
    )

    private val protectedFiles = setOf("config_laya.txt", "laya_settings.json", "laya_memory_fts.db", "suivi_candidatures.csv")
    private val knownExts = setOf("md", "py", "kt", "txt", "json", "csv", "pdf", "sh", "c", "cpp", "h", "sql", "xml", "yaml", "yml", "db", "jpg", "png", "wav", "m4a")

    private fun safeResolve(root: File, rawPath: String): File {
        val rootCan = root.canonicalFile
        var rel = rawPath.trim()
            .replace("/storage/emulated/0/Download/LayaOmni/", "")
            .replace("Download/LayaOmni/", "")
            .replace("LayaOmni/", "")
            .trimStart('/')
        if (rel.isBlank()) return rootCan
        val cand = File(rootCan, rel).canonicalFile
        require(cand.path == rootCan.path || cand.path.startsWith(rootCan.path + File.separator)) {
            "Accès refusé hors du périmètre strict LayaOmni/ !"
        }
        return cand
    }

    private fun extractFilePathFromSentence(text: String): String? {
        val pathRx = Regex("""(?:LayaOmni/)?([A-Za-z0-9_./-]+\.(?:md|py|kt|txt|json|csv|pdf|sh|c|cpp|h|sql|xml|yaml|yml|db|jpg|png|wav|m4a))""", RegexOption.IGNORE_CASE)
        return pathRx.find(text)?.groupValues?.get(1)
    }

    private fun extractExtension(text: String): String? {
        val m = Regex("""(?:^|\s|\.)(md|py|kt|txt|json|csv|pdf|sh|c|cpp|h|sql|xml|yaml|yml)\b""", RegexOption.IGNORE_CASE).find(text)
        return m?.groupValues?.get(1)?.lowercase()?.takeIf { it in knownExts }
    }

    private fun findBestFileMatch(root: File, queryOrName: String, includeChat: Boolean = false): File? {
        val cleanName = queryOrName.substringAfterLast('/').trim().lowercase()
        if (cleanName.isBlank()) return null
        val candidates = root.walkTopDown()
            .filter { it.isFile && !it.parentFile.name.equals("Temp", true) }
            .filter { includeChat || !it.relativeTo(root).path.startsWith("Chat" + File.separator) }
            .toList()
        return candidates.firstOrNull { it.name.equals(cleanName, true) }
            ?: candidates.firstOrNull { it.nameWithoutExtension.equals(cleanName.substringBeforeLast('.'), true) }
            ?: candidates.firstOrNull { cleanName in it.name.lowercase() }
    }

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val root = ctx.storageGuard.rootDir().canonicalFile
        val cleanedInput = if ("Demande :" in input) input.substringAfterLast("Demande :").trim() else input.trim()
        val trimmed = cleanedInput
        val low = trimmed.lowercase()
        val includeChat = "chat" in low || "discussion" in low || "archive" in low

        val extractedPath = extractFilePathFromSentence(trimmed)
        val extractedExt = extractExtension(trimmed)
        val wantsDir = Regex("""\b(dossiers?|r[eé]pertoires?|folders?)\b""", RegexOption.IGNORE_CASE).containsMatchIn(low)
        val wantsFile = Regex("""\b(fichiers?|files?|scripts?)\b""", RegexOption.IGNORE_CASE).containsMatchIn(low)
        val wantsRead = Regex("""\b(lis|lit|lire|ouvre|ouvrir|affiche|contenu|analyse|corrige|r[eé]sume|explique|inspecte)\b""", RegexOption.IGNORE_CASE).containsMatchIn(low)
        val wantsList = Regex("""\b(lister?|ls|arborescence|quels sont les)\b""", RegexOption.IGNORE_CASE).containsMatchIn(low)
        val wantsSearch = Regex("""\b(cherche|trouve|localise|o[ùu] est|o[ùu] se trouve)\b""", RegexOption.IGNORE_CASE).containsMatchIn(low)

        val opIntent = when {
            trimmed.isBlank() || low in setOf("lister", "ls", "lister fichiers", "lister les fichiers", "lister dossiers", "lister les dossiers") ->
                FileOpIntent(op = if (wantsDir && !wantsFile) "find_dir" else "list", path = "", includeChat = includeChat)
            low.startsWith("lister ") || low.startsWith("ls ") -> {
                val arg = trimmed.substringAfter(" ").trim()
                if (arg.lowercase() in setOf("fichiers", "les fichiers", "dossiers", "les dossiers")) {
                    FileOpIntent(op = if ("dossier" in arg.lowercase()) "find_dir" else "find_file", query = "", includeChat = includeChat)
                } else {
                    FileOpIntent(op = "list", path = arg, includeChat = includeChat)
                }
            }
            low.startsWith("exporte pdf ") -> FileOpIntent(op = "export_pdf", path = trimmed.removePrefix("exporte pdf ").trim())
            low.startsWith("renomme ") && (" -> " in trimmed || " en " in trimmed) -> {
                val sep = if (" -> " in trimmed) " -> " else " en "
                val rest = trimmed.substringAfter(" ")
                FileOpIntent(op = "rename", path = rest.substringBefore(sep).trim(), newPath = rest.substringAfter(sep).trim())
            }
            (low.startsWith("écris ") || low.startsWith("ecris ") || low.startsWith("ajoute ")) && "|" in trimmed -> {
                val isApp = low.startsWith("ajoute ")
                val rest = trimmed.substringAfter(" ")
                FileOpIntent(op = if (isApp) "append" else "write", path = rest.substringBefore("|").trim(), content = rest.substringAfter("|").trim())
            }
            extractedPath != null && (wantsRead || !wantsSearch) ->
                FileOpIntent(op = "read", path = extractedPath, includeChat = includeChat)
            extractedExt != null && (wantsSearch || wantsList || wantsFile) ->
                FileOpIntent(op = "find_ext", query = extractedExt, includeChat = includeChat)
            wantsDir && !wantsFile -> {
                val cleanQ = trimmed.replace(Regex("""\b(cherche|trouve|localise|liste|lister|les?|des?|un|dossiers?|r[eé]pertoires?|folders?|dans|layaomni)\b""", RegexOption.IGNORE_CASE), " ").replace(Regex("\\s+"), " ").trim()
                FileOpIntent(op = "find_dir", query = cleanQ, includeChat = includeChat)
            }
            wantsSearch || wantsFile -> {
                val cleanQ = (extractedPath ?: trimmed)
                    .replace(Regex("""\b(cherche|trouve|localise|o[ùu] est|o[ùu] se trouve|le|la|les|un|une|des|fichiers?|files?|dans|layaomni|et|corrige|analyse|r[eé]sume|erreurs?|bugs?)\b""", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("\\s+"), " ").trim()
                FileOpIntent(op = "find_file", query = cleanQ, includeChat = includeChat)
            }
            else -> parseNaturalFileCommand(trimmed, ctx) ?: FileOpIntent(op = "find_file", query = trimmed, includeChat = includeChat)
        }

        runCatching {
            when (opIntent.op.lowercase()) {
                "list" -> {
                    val target = safeResolve(root, opIntent.path)
                    if (!target.exists()) error("Dossier introuvable dans LayaOmni/ : ${opIntent.path}")
                    val items = target.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name }))?.take(60).orEmpty()
                    val listing = items.joinToString("\n") { f ->
                        val rel = f.relativeTo(root).path
                        if (f.isDirectory) "📁 **$rel/**" else "📄 `$rel` (${f.length() / 1024} Ko)"
                    }.ifBlank { "(Dossier vide)" }
                    SkillResult.Markdown("LayaOmni/${target.relativeTo(root).path.ifBlank { "" }}", listing, "Sandbox LayaOmni")
                }
                "find_dir" -> {
                    val q = opIntent.query.trim().lowercase()
                    val dirs = root.walkTopDown()
                        .filter { it.isDirectory && it != root && !it.name.equals("Temp", true) }
                        .filter { q.isBlank() || q in it.relativeTo(root).path.lowercase() }
                        .take(30)
                        .toList()
                    val body = if (dirs.isEmpty()) "Aucun dossier trouvé pour « $q » dans LayaOmni/."
                    else dirs.joinToString("\n") { d -> "📁 `LayaOmni/${d.relativeTo(root).path}/`" }
                    SkillResult.Markdown("Dossiers LayaOmni/${if (q.isNotBlank()) " ($q)" else ""}", body, "Sandbox LayaOmni")
                }
                "find_ext" -> {
                    val ext = opIntent.query.trim().trimStart('.').lowercase()
                    val files = root.walkTopDown()
                        .filter { it.isFile && !it.parentFile.name.equals("Temp", true) }
                        .filter { opIntent.includeChat || !it.relativeTo(root).path.startsWith("Chat" + File.separator) }
                        .filter { it.extension.equals(ext, true) }
                        .take(35)
                        .toList()
                    val body = if (files.isEmpty()) "Aucun fichier `.$ext` trouvé dans LayaOmni/."
                    else files.joinToString("\n") { f -> "📄 `LayaOmni/${f.relativeTo(root).path}` (${f.length() / 1024} Ko)" }
                    SkillResult.Markdown("Fichiers .$ext dans LayaOmni/", body, "Sandbox LayaOmni")
                }
                "find", "find_file" -> {
                    val q = opIntent.query.ifBlank { opIntent.path }.trim().lowercase()
                    val tokens = q.split(Regex("\\s+")).filter { it.length >= 2 }
                    val matches = root.walkTopDown()
                        .filter { it.isFile && !it.parentFile.name.equals("Temp", true) }
                        .filter { opIntent.includeChat || !it.relativeTo(root).path.startsWith("Chat" + File.separator) }
                        .mapNotNull { f ->
                            val rel = f.relativeTo(root).path.lowercase()
                            val nameOnly = f.name.lowercase()
                            val exactBonus = if (q.isNotBlank() && (nameOnly == q || f.nameWithoutExtension.lowercase() == q)) 20 else 0
                            val nameHit = if (tokens.isEmpty()) 1 else tokens.count { it in rel } * 5
                            val score = exactBonus + nameHit
                            if (score > 0) f to score else null
                        }
                        .sortedByDescending { it.second }
                        .take(25)
                        .toList()
                    val body = if (matches.isEmpty()) "Aucun fichier trouvé pour « $q » dans LayaOmni/."
                    else matches.joinToString("\n") { (f, _) -> "📄 `LayaOmni/${f.relativeTo(root).path}` (${f.length() / 1024} Ko)" }
                    SkillResult.Markdown("Recherche Fichiers LayaOmni/ ($q)", body, "Sandbox LayaOmni")
                }
                "read" -> {
                    var target = safeResolve(root, opIntent.path)
                    if (!target.isFile) {
                        target = findBestFileMatch(root, opIntent.path, includeChat = true)
                            ?: error("Fichier introuvable dans LayaOmni/ : ${opIntent.path}")
                    }
                    if (target.extension.equals("db", true) || target.extension.equals("pdf", true)) {
                        return@withContext SkillResult.Files("Fichier binaire", "Ouvrable directement depuis `LayaOmni/${target.relativeTo(root).path}`.", listOf(target.absolutePath))
                    }
                    SkillResult.Markdown("Lecture : LayaOmni/${target.relativeTo(root).path}", target.readText(Charsets.UTF_8).take(12_000), "Sandbox LayaOmni")
                }
                "write", "append" -> {
                    val target = safeResolve(root, opIntent.path)
                    if (target.name in protectedFiles) error("Fichier critique protégé contre l'écrasement : ${target.name}")
                    target.parentFile?.mkdirs()
                    if (opIntent.op == "append" && target.exists()) target.appendText("\n${opIntent.content}\n", Charsets.UTF_8)
                    else target.writeText(opIntent.content, Charsets.UTF_8)
                    SkillResult.Markdown("Fichier enregistré", "✅ Écrit dans `LayaOmni/${target.relativeTo(root).path}` (${target.length()} octets).", "Sandbox LayaOmni")
                }
                "rename" -> {
                    val src = safeResolve(root, opIntent.path)
                    val dst = safeResolve(root, opIntent.newPath)
                    if (!src.exists()) error("Source introuvable : ${opIntent.path}")
                    if (src.name in protectedFiles) error("Fichier critique protégé : ${src.name}")
                    dst.parentFile?.mkdirs()
                    if (!src.renameTo(dst)) error("Échec du renommage.")
                    SkillResult.Markdown("Renommage OK", "✅ `${src.relativeTo(root).path}` → `LayaOmni/${dst.relativeTo(root).path}`", "Sandbox LayaOmni")
                }
                "export_pdf" -> {
                    val src = safeResolve(root, opIntent.path)
                    if (!src.isFile) error("Fichier source introuvable : ${opIntent.path}")
                    val text = src.readText(Charsets.UTF_8)
                    val pdfOut = File(src.parentFile, "${src.nameWithoutExtension}.pdf")
                    pdfRenderer.renderMarkdownToPdf(src.nameWithoutExtension, text, pdfOut)
                    SkillResult.Files("Export PDF Sandbox", "PDF généré dans `LayaOmni/${pdfOut.relativeTo(root).path}`.", listOf(pdfOut.absolutePath))
                }
                else -> error("Action fichier inconnue : ${opIntent.op}")
            }
        }.getOrElse { SkillResult.Error("Gestionnaire LayaOmni/ : ${it.message}") }
    }

    private suspend fun parseNaturalFileCommand(query: String, ctx: SkillContext): FileOpIntent? {
        val prompt = """Traduis cette demande sur les fichiers locaux (uniquement dans LayaOmni/) en JSON strict :
{"op":"list|find_file|find_dir|find_ext|read|write|append|rename|export_pdf","path":"chemin relatif","newPath":"","query":"mots-cles","content":"texte si write/append"}
Demande : "$query" """
        val resp = ctx.aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0).getOrNull() ?: return null
        val raw = resp.text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
        return runCatching { json.decodeFromString<FileOpIntent>(raw) }.getOrNull()
    }
}

/**
 * 3. Chaineur Multi-Outils borne (max 3 etapes)
 */
class AgentChainNativeSkill(
    private val registryProvider: () -> SkillRegistry,
    private val pdfRenderer: NativePdfRenderer
) : NativeSkill {
    override val id = "agent_chain"
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    @Serializable
    private data class ChainStep(val tool: String = "", val input: String = "")
    @Serializable
    private data class ChainPlan(val steps: List<ChainStep> = emptyList())

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        if (input.isBlank()) {
            return SkillResult.Markdown(
                "Chaîneur Multi-Outils (Max 3 étapes)",
                "Décris une tâche nécessitant plusieurs outils à la suite.\nExemples :\n- *« Cherche google/litert sur GitHub puis résume ses points forts »*\n- *« Calcule sqrt(144)*25 puis cherche le résultat dans mes fichiers »*\n- *« Récupère la météo de Paris et exporte en PDF dans Chat/meteo_paris.pdf »*"
            )
        }

        val planPrompt = """Décompose cette tâche en un plan séquentiel STRICT de 1 à 3 étapes max.
Outils autorisés :
- "math_calc" (calculs/conversions)
- "laya_files" (list/find/read/write/rename/export_pdf dans LayaOmni/)
- "weather_now" (météo d'une ville)
- "ping_diag" (latence réseau hôte)
- "web_scrape" (extraire texte d'une URL)
- "medical_fts_lookup" (fiche maladie/symptômes)
- "conn_github_explorer" (API GitHub)
- "conn_rss_reader" (flux RSS)
- "conn_memory_fts" (recherche mémoire cognitive)
- "LLM_SYNTH" (synthèse/mise en forme finale de {{prev}})
- "EXPORT_PDF" (exporte {{prev}} en PDF dans Download/LayaOmni/Chat/)

Tu peux utiliser {{prev}} dans "input" pour réutiliser la sortie de l'étape précédente.
JSON strict : {"steps":[{"tool":"...","input":"..."}]}
TÂCHE : "$input" """

        val planRes = ctx.aiRouter.generate(planPrompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0)
            .getOrElse { return SkillResult.Error("Planification Chaîneur échouée : ${it.message}") }
        val raw = planRes.text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
        val plan = runCatching { json.decodeFromString<ChainPlan>(raw) }
            .getOrElse { return SkillResult.Error("Plan JSON invalide : ${it.message}") }

        val steps = plan.steps.take(3)
        if (steps.isEmpty()) return SkillResult.Error("Aucune étape planifiée.")

        val reg = registryProvider()
        val trace = StringBuilder()
        var prev = input
        val createdFiles = mutableListOf<String>()

        for ((idx, step) in steps.withIndex()) {
            val resolvedInput = step.input.replace("{{prev}}", prev.take(10_000))
            trace.append("### Étape ${idx + 1}/${steps.size} : `${step.tool}`\n")
            when (step.tool.uppercase()) {
                "LLM_SYNTH" -> {
                    val r = ctx.aiRouter.generate(resolvedInput.ifBlank { "Synthétise clairement :\n\n$prev" }, mode = AiMode.FAST_ECONOMY)
                        .getOrElse { return SkillResult.Error("Étape ${idx + 1} LLM : ${it.message}") }
                    prev = r.text
                    trace.append(prev.take(1500)).append("\n\n")
                }
                "EXPORT_PDF" -> {
                    val out = File(ctx.storageGuard.chatDir, "Chain_${System.currentTimeMillis() / 1000}.pdf")
                    pdfRenderer.renderMarkdownToPdf("Chaîneur — ${input.take(35)}", prev, out)
                    createdFiles += out.absolutePath
                    prev = "PDF généré : Download/LayaOmni/Chat/${out.name}"
                    trace.append(prev).append("\n\n")
                }
                else -> {
                    when (val res = reg.executeSkillById(step.tool, resolvedInput, ctx)) {
                        is SkillResult.Markdown -> {
                            prev = res.content
                            trace.append(prev.take(1500)).append("\n\n")
                        }
                        is SkillResult.Files -> {
                            prev = "${res.message}\n${res.paths.joinToString("\n")}"
                            createdFiles += res.paths
                            trace.append(prev).append("\n\n")
                        }
                        is SkillResult.Error -> return SkillResult.Error("Étape ${idx + 1} (${step.tool}) : ${res.message}")
                    }
                }
            }
        }

        val finalOut = buildString {
            append(prev).append("\n\n---\n### Trace d'exécution (${steps.size} étapes)\n")
            append(trace.toString().take(3500))
        }
        return if (createdFiles.isNotEmpty()) {
            SkillResult.Files("Chaîneur (${steps.size} étapes)", finalOut, createdFiles)
        } else {
            SkillResult.Markdown("Chaîneur (${steps.size} étapes)", finalOut)
        }
    }
}
