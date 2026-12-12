package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.pdf.NativePdfRenderer
import com.bennoura.laya.skills.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Calculateur scientifique déterministe : toutes les expressions sont
 * évaluées localement par MatlabExpressionEngine, sans appel au modèle.
 */
class MatlabCalcNativeSkill : NativeSkill {
    override val id = "matlab_calc"

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val raw = input.trim()
        if (raw.isBlank()) return SkillResult.Markdown(
            "Calculateur Ingénieur (0-Token)",
            "Exemples :\n- \`[1 2; 3 4] * [5; 6]\`\n- \`A = [1 2; 3 4]; det(A)\`\n- \`inv(A)\`, \`A \\\\ b\`, \`eig(A)\`, \`fft([1 2 3 4])\`\n- \`eye(3)\`, \`zeros(2,3)\`, \`ones(2,2)\`\n- \`sqrt(144) + 2^10 * sin(pi/6)\`\n- \`convertis 20 dBm en mW\`"
        )
        return runCatching {
            if (CONVERSION_PATTERN.containsMatchIn(raw)) return@runCatching handleConversion(raw)
            if (Regex("^0x[0-9a-f]+$", RegexOption.IGNORE_CASE).matches(raw)) {
                val v = raw.drop(2).toLong(16)
                return@runCatching SkillResult.Markdown("Conversion Base", "- **Hex** : \`$raw\`\n- **Décimal** : \`$v\`\n- **Binaire** : \`0b\${v.toString(2)}\`")
            }
            if (Regex("^0b[01]+$", RegexOption.IGNORE_CASE).matches(raw)) {
                val v = raw.drop(2).toLong(2)
                return@runCatching SkillResult.Markdown("Conversion Base", "- **Binaire** : \`$raw\`\n- **Décimal** : \`$v\`\n- **Hex** : \`0x\${v.toString(16).uppercase()}\`")
            }
            val normalized = raw.replace(Regex("(?i)^(calcule|calculer|résous|resous|évalue|evalue)\\s+"), "")
            val expression = normalized.replace(
                Regex("\\b(sqrt|sin|cos|tan|exp|log10|log)\\s+(-?(?:\\d+(?:\\.\\d*)?|\\.\\d+))\\b", RegexOption.IGNORE_CASE)
            ) { "\${it.groupValues[1]}(\${it.groupValues[2]})" }
            val result = runCatching { MatlabExpressionEngine.evaluate(expression) }
            if (result.isSuccess) {
                val value = result.getOrThrow()
                return@runCatching SkillResult.Markdown(
                    "Calculateur Ingénieur (0-Token)",
                    "- **Expression** : \`$expression\`\n\n\${MatlabExpressionEngine.toMarkdown(value)}",
                    "Moteur matriciel Kotlin déterministe"
                )
            }
            val nums = Regex("""-?\\d+(?:[.,]\\d+)?""").findAll(raw)
                .mapNotNull { it.value.replace(",", ".").toDoubleOrNull() }.toList()
            if (nums.size >= 2 && !looksLikeMatrixOrFunction(raw)) return@runCatching handleStats(raw)
            SkillResult.Error("Calcul impossible : \${result.exceptionOrNull()?.message ?: "expression invalide"}")
        }.getOrElse { SkillResult.Error("Calcul impossible : \${it.message}") }
    }

    private fun looksLikeMatrixOrFunction(s: String): Boolean =
        '[' in s || ']' in s || '\\\\' in s || Regex("""\\.\\*|\\./|\\.\\^|\\b(det|inv|eig|fft|eye|zeros|ones|trace|norm)\\s*\\(""", RegexOption.IGNORE_CASE).containsMatchIn(s)

    companion object {
        val CONVERSION_PATTERN: Regex =
            Regex("""(-?\\d+(?:[.,]\\d+)?)\\s*([a-zA-Z°/%]+)\\s+(?:en|to|->|vers)\\s+([a-zA-Z°/%]+)""", RegexOption.IGNORE_CASE)

        private val SUPPORTED_UNIT_PAIRS: Set<Pair<String, String>> = setOf(
            "dbm" to "mw", "mw" to "dbm", "dbm" to "w", "w" to "dbm",
            "bar" to "pa", "pa" to "bar", "bar" to "psi", "psi" to "bar",
            "deg" to "rad", "rad" to "deg", "c" to "f", "°c" to "°f",
            "f" to "c", "°f" to "°c", "c" to "k", "°c" to "k",
            "k" to "c", "k" to "°c", "mbps" to "mo/s", "mo/s" to "mbps",
            "go" to "mo", "gb" to "mb", "mo" to "go", "mb" to "gb",
            "km/h" to "m/s", "m/s" to "km/h"
        )

        fun isSupportedConversion(raw: String): Boolean {
            val q = raw.trim()
            if (q.length > 80 || '\n' in q) return false
            val m = CONVERSION_PATTERN.find(q) ?: return false
            return (m.groupValues[2].lowercase() to m.groupValues[3].lowercase()) in SUPPORTED_UNIT_PAIRS
        }
    }

    private fun handleStats(numsRaw: String): SkillResult {
        val nums = Regex("""-?\\d+(?:[.,]\\d+)?""").findAll(numsRaw)
            .mapNotNull { it.value.replace(",", ".").toDoubleOrNull() }.toList().sorted()
        if (nums.isEmpty()) return SkillResult.Error("Aucun nombre détecté pour les statistiques.")
        val n = nums.size; val sum = nums.sum(); val mean = sum / n
        val median = if (n % 2 == 1) nums[n / 2] else (nums[n / 2 - 1] + nums[n / 2]) / 2.0
        val variance = nums.sumOf { (it - mean) * (it - mean) } / n
        return SkillResult.Markdown(
            "Statistiques ($n valeurs)",
            "- **Min / Max** : \${nums.first()} / \${nums.last()}\n- **Somme** : $sum\n- **Moyenne** : $mean\n- **Médiane** : $median\n- **Écart-type (σ)** : \${kotlin.math.sqrt(variance)}",
            "Moteur Kotlin déterministe"
        )
    }

    private fun handleConversion(raw: String): SkillResult {
        val m = CONVERSION_PATTERN.find(raw) ?: error("Format attendu : '<valeur> <unité1> en <unité2>'")
        val v = m.groupValues[1].replace(",", ".").toDouble()
        val u1 = m.groupValues[2].lowercase(); val u2 = m.groupValues[3].lowercase()
        val out = convertUnits(v, u1, u2)
        return SkillResult.Markdown("Conversion ($u1 → $u2)", "**$v $u1** = **$out $u2**", "Moteur Kotlin déterministe")
    }

    private fun convertUnits(v: Double, u1: String, u2: String): String {
        val fmt: (Double) -> String = { String.format(java.util.Locale.US, "%.6g", it) }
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

    private val protectedFiles = setOf("config_laya.txt", "laya_settings.json", "laya_memory_fts.db")
    private val knownExts = setOf("md", "py", "kt", "txt", "json", "csv", "pdf", "sh", "c", "cpp", "h", "sql", "xml", "yaml", "yml", "db", "jpg", "png", "wav", "m4a")

    private fun safeResolve(root: File, rawPath: String): File {
        val rootCan = root.canonicalFile
        var rel = rawPath.trim()
            .replace("/storage/emulated/0/Download/LayaOmni/", "")
            .replace("/storage/emulated/0/Download/LayaOmni", "")
            .replace("Download/LayaOmni/", "")
            .replace("Download/LayaOmni", "")
            .replace("LayaOmni/", "")
            .trim('/')
        if (rel.isBlank() || rel.equals("LayaOmni", true) || rel == ".") return rootCan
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
            .filter { it.isFile && !it.relativeTo(root).path.startsWith("Temp" + File.separator + "slot_") }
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

        // ZÉRO mot-clé (2026-12-09) : tout le dispatch par listes de mots
        // (lire/renommer/lister/chercher...) est supprimé. L'opération est
        // comprise par le SENS de la demande, via le modèle
        // (`parseNaturalFileCommand`, déjà sémantique). Repli structurel
        // uniquement si le modèle ne répond pas : chemin explicite dans
        // la phrase → lecture, extension explicite → recherche par
        // extension, sinon recherche par nom de fichier.
        val opIntent = if (trimmed.isBlank()) {
            FileOpIntent(op = "list", path = "")
        } else {
            parseNaturalFileCommand(trimmed, ctx) ?: structuralFallback(trimmed)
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
                        .filter { it.isFile && it.parentFile?.name?.equals("Temp", true) != true }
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
                        .filter { it.isFile && it.parentFile?.name?.equals("Temp", true) != true }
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
                    val rawTarget = opIntent.path.ifBlank { opIntent.query }.trim()
                    if (rawTarget.isBlank()) {
                        error("Précise le nom ou le chemin du fichier à lire dans LayaOmni/ (ex. Temp/test.txt).")
                    }
                    var target = safeResolve(root, rawTarget)
                    if (!target.isFile) {
                        target = findBestFileMatch(root, rawTarget, includeChat = true)
                            ?: error("Fichier introuvable dans LayaOmni/ : $rawTarget")
                    }
                    if (target.extension.equals("db", true) || target.extension.equals("pdf", true)) {
                        return@withContext SkillResult.Files("Fichier binaire", "Ouvrable directement depuis `LayaOmni/${target.relativeTo(root).path}`.", listOf(target.absolutePath))
                    }
                    val fullText = target.readText(Charsets.UTF_8)
                    val searchQ = opIntent.query.trim()
                    val bodyText = if (searchQ.isNotBlank() && fullText.length > 4_000) {
                        val terms = searchQ.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
                        val lines = fullText.lines()
                        val hitIndices = lines.indices.filter { idx -> terms.any { t -> t in lines[idx].lowercase() } }
                        if (hitIndices.isNotEmpty()) {
                            val selected = linkedSetOf<Int>()
                            hitIndices.take(6).forEach { hit ->
                                for (i in (hit - 6).coerceAtLeast(0)..(hit + 18).coerceAtMost(lines.lastIndex)) selected += i
                            }
                            selected.joinToString("\n") { lines[it] }.take(24_000)
                        } else fullText.take(24_000)
                    } else fullText.take(24_000)
                    SkillResult.Markdown("Lecture : LayaOmni/${target.relativeTo(root).path}", bodyText, "Sandbox LayaOmni")
                }
                "write", "append" -> {
                    if (opIntent.content.isBlank()) {
                        error("Précise le texte exact à écrire dans le fichier (écriture vide refusée pour ne pas effacer le contenu).")
                    }
                    val rawPath = opIntent.path.ifBlank { opIntent.query }.trim()
                    if (rawPath.isBlank()) error("Précise le chemin du fichier à écrire dans LayaOmni/.")
                    var target = safeResolve(root, rawPath)
                    if (!target.exists() && '/' !in rawPath) {
                        val noSpaceStem = File(rawPath).nameWithoutExtension.replace(" ", "")
                        if (noSpaceStem.isNotBlank()) {
                            findBestFileMatch(root, rawPath, includeChat = false)?.let { target = it }
                                ?: root.walkTopDown()
                                    .filter { it.isFile && !it.relativeTo(root).path.startsWith("Temp" + File.separator + "slot_") && !it.relativeTo(root).path.startsWith("Chat" + File.separator) }
                                    .firstOrNull { it.nameWithoutExtension.replace(" ", "").equals(noSpaceStem, true) }
                                    ?.let { target = it }
                        }
                    }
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
        // Prompt externalisé (System/prompts/file_command.md) : zéro
        // instruction en dur ici. Sans prompt lisible, on renonce et
        // le repli structurel prend le relais.
        val template = ctx.storageGuard.readFileCommandPrompt().takeIf { it.isNotBlank() } ?: return null
        val prompt = "$template\nDemande : \"$query\""
        val resp = ctx.aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0).getOrNull() ?: return null
        val raw = resp.text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
        return runCatching { json.decodeFromString<FileOpIntent>(raw) }.getOrNull()
    }

    /** Repli structurel (sans modèle) : chemin → lecture, extension → recherche, sinon recherche par nom. */
    private fun structuralFallback(trimmed: String): FileOpIntent {
        val extractedPath = extractFilePathFromSentence(trimmed)
        if (extractedPath != null) return FileOpIntent(op = "read", path = extractedPath)
        val extractedExt = extractExtension(trimmed)
        if (extractedExt != null) return FileOpIntent(op = "find_ext", query = extractedExt)
        return FileOpIntent(op = "find_file", query = trimmed)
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

        // Prompt externalisé (System/prompts/agent_chain.md) ; la
        // liste des outils vient de la base Room (skills APPROVED) —
        // aucune liste d'outils en dur.
        val reg = registryProvider()
        val planTemplate = ctx.storageGuard.readAgentChainPrompt().takeIf { it.isNotBlank() }
            ?: return SkillResult.Error("Prompt du chaîneur introuvable : vérifie System/prompts/agent_chain.md.")
        val toolsBlock = runCatching { reg.listApprovedSkills() }.getOrNull().orEmpty()
            .joinToString("\n") { "- \"${it.id}\" (${it.name} — ${it.description.take(120)})" }
            .ifBlank { "(aucun outil disponible)" }
        val planPrompt = "$planTemplate\n\nOutils disponibles (APPROVED) :\n$toolsBlock\n\nTÂCHE : \"$input\""

        val planRes = ctx.aiRouter.generate(planPrompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0)
            .getOrElse { return SkillResult.Error("Planification Chaîneur échouée : ${it.message}") }
        val raw = planRes.text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
        val plan = runCatching { json.decodeFromString<ChainPlan>(raw) }
            .getOrElse { return SkillResult.Error("Plan JSON invalide : ${it.message}") }

        val steps = plan.steps.take(3)
        if (steps.isEmpty()) return SkillResult.Error("Aucune étape planifiée.")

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
