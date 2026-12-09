package com.bennoura.laya.skills.coder

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.StorageGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.File
import java.net.URLEncoder

data class LanguageRepoProfile(
    // ZÉRO mot-clé (2026-12-09) : le champ `keywords` est supprimé —
    // le profil est choisi par le sens de la demande (voir detectProfile).
    val language: String,
    val repos: List<String>,
    val compilerHints: String
)

data class PolyglotCoderResult(
    val title: String,
    val markdown: String,
    val outputFiles: List<File>,
    val modelUsed: String?
)

class PolyglotCoderEngine(
    private val http: OkHttpClient,
    private val vault: SecretVault,
    private val aiRouter: UnifiedAiRouter,
    private val storageGuard: StorageGuard
) {
    private val json = Json { ignoreUnknownKeys = true }

    val catalog: List<LanguageRepoProfile> = listOf(
        LanguageRepoProfile("C / POSIX",  listOf("Ploos-AS/EduPOSIX", "TheLearningHubOrg/learn-c", "nixii/learn-c"), "gcc -std=c11 -Wall -Wextra -Werror -pedantic | clang | arm-none-eabi-gcc | aarch64-linux-android-clang"),
        LanguageRepoProfile("C++ / Embarqué",  listOf("isocpp/CppCoreGuidelines", "AnthonyCalandra/modern-cpp-features", "espressif/esp-idf"), "g++ -std=c++20 -Wall -Wextra | cmake -B build | idf.py build | pio run"),
        LanguageRepoProfile("Python",  listOf("TheAlgorithms/Python", "astral-sh/ruff", "satwikkansal/wtfpython"), "python3 -m py_compile | pytest -q | ruff check | pyinstaller"),
        LanguageRepoProfile("Rust",  listOf("rust-lang/rustlings", "TheAlgorithms/Rust"), "cargo check | cargo clippy -- -D warnings | cargo build --release"),
        LanguageRepoProfile("Go",  listOf("quii/learn-go-with-tests", "golang/example"), "go vet ./... | go test ./... | CGO_ENABLED=0 go build"),
        LanguageRepoProfile("Kotlin / Android",  listOf("android/architecture-samples", "Kotlin/kotlinx.coroutines"), "./gradlew assembleDebug | kotlinc -include-runtime -d app.jar"),
        LanguageRepoProfile("Shell / Bash / POSIX sh",  listOf("dylanaraps/pure-sh-bible", "koalaman/shellcheck"), "sh -n script.sh | shellcheck script.sh | chmod +x"),
        LanguageRepoProfile("TypeScript / JS / Node",  listOf("airbnb/javascript", "type-challenges/type-challenges"), "npx tsc --noEmit | node --check | npm run build"),
        LanguageRepoProfile("SQL / SQLite",  listOf("sqlite/sqlite"), "sqlite3 db.sqlite '.read schema.sql'"),
        LanguageRepoProfile("Zig / Bas niveau",  listOf("ziglang/zig"), "zig build-exe -O ReleaseSafe")
    )

    suspend fun run(userRequest: String): Result<PolyglotCoderResult> = withContext(Dispatchers.IO) {
        val req = userRequest.trim()
        if (req.isBlank()) {
            return@withContext Result.success(
                PolyglotCoderResult(
                    title = "Codeur Polyglotte — Cadrage requis",
                    markdown = buildQuestionnaireMarkdown(null),
                    outputFiles = emptyList(),
                    modelUsed = null
                )
            )
        }

        // ZÉRO seuil (2026-12-09) : le modèle juge sémantiquement
        // s'il manque une cible technique (langage, plateforme,
        // matériel, objectif précis) pour coder directement, ou si
        // la demande suffit telle quelle.
        val looksUnderspecified = isUnderspecified(req)
        if (looksUnderspecified) {
            val matchedProfile = detectProfile(req)
            return@withContext Result.success(
                PolyglotCoderResult(
                    title = "Questions Cible & Spécifications (${matchedProfile.language})",
                    markdown = buildQuestionnaireMarkdown(matchedProfile, req),
                    outputFiles = emptyList(),
                    modelUsed = null
                )
            )
        }

        // Extraction structurelle du n° de série / modèle (pas une
        // détection d'intention) : calibre la recherche hardware.
        val hasSerial = Regex("""(?:serial|s/n|sn|réf|ref|mod[èe]le|carte|mcu|cpu|chip|board)\s*[:=#]?\s*([A-Za-z0-9._-]{4,})""", RegexOption.IGNORE_CASE).find(req)
        val profile = detectProfile(req)
        val serialOrHw = hasSerial?.groupValues?.getOrNull(1).orEmpty()

        // 1. Recherche hardware web si n° de série / modèle présent
        val hardwareNotes = if (serialOrHw.isNotBlank()) lookupHardwareSpecs(serialOrHw) else ""

        // 2. Navigation temps réel dans les dépôts GitHub du langage
        val repoContext = fetchGitHubReposContext(profile, req)

        // 3. Génération du code + suite de tests + commandes de compilation cible
        val genPrompt = """
Tu es un Architecte Compilateur & Développeur Polyglotte Senior (${profile.language}).
Suis impérativement les conventions, idiomes et structure des dépôts de référence fournis ci-dessous.

RÈGLES STRICTES :
1. Si des informations matérielles / Serial Number sont fournies, calibre exactement les registres, broches, endianness, bibliothèques, cross-compilateur et flags pour cette cible.
2. Produis du code COMPLET, prêt à compiler sans aucun placeholder (`TODO` interdit).
3. Fournis dans cet ordre avec des blocs ```lang précis :
   - **Architecture & Navigation dépôts** (fichiers/patterns inspirés des repos)
   - **Code Source Principal** (bloc ``` avec nom de fichier en 1re ligne commentaire)
   - **Tests Unitaires / Vérification** (script ou main de test pour prouver zéro bug)
   - **Makefile / Script de Compilation Cible** (`build_and_test.sh` avec cross-compilation, vérification syntaxique et binaire final)

DÉPÔTS DE RÉFÉRENCE (${profile.repos.joinToString(", ")}) :
$repoContext

OUTIL DE COMPILATION RECOMMANDÉ :
${profile.compilerHints}

${if (hardwareNotes.isNotBlank()) "RECHERCHE HARDWARE / COMPOSANTS ($serialOrHw) :\n$hardwareNotes\n" else ""}
DEMANDE UTILISATEUR (Cible / Objectif / Specs) :
$req
""".trimIndent()

        val draft = aiRouter.generate(genPrompt, mode = AiMode.FAST_ECONOMY, temperature = 0.15, allowLocalFallback = true)
            .getOrElse { return@withContext Result.failure(it) }

        // 4. Pass d'auto-audit / chasse aux bugs (stateless)
        val auditPrompt = """
Tu es un compilateur humain et auditeur sécurité strict pour ${profile.language}.
Relis le code généré ci-dessous pour détecter : erreurs de syntaxe, fuites mémoire, buffer overflow, bashismes si POSIX, imports manquants, flags de compilation faux ou incompatibilités avec la cible.
Si tu trouves un bug, corrige-le et fournis le CODE FINAL CORRIGÉ COMPLET + la commande de test/compilation exacte. Sinon valide explicitement "AUDIT : 0 BUG CRITIQUE DÉTECTÉ" puis résume comment compiler.

SPEC CIBLE : $req
CODE À AUDITER :
${draft.text.take(18_000)}
""".trimIndent()

        val audited = aiRouter.generate(auditPrompt, mode = AiMode.FAST_ECONOMY, temperature = 0.05, history = emptyList(), keepLocalConversation = false)
            .getOrNull()

        val finalMd = buildString {
            append("# Codeur Polyglotte — ${profile.language}\n")
            append("**Dépôts consultés** : ${profile.repos.joinToString(" • ")}\n\n")
            if (hardwareNotes.isNotBlank()) {
                append("## Hardware identifié ($serialOrHw)\n")
                append(hardwareNotes).append("\n\n")
            }
            append(draft.text)
            if (audited != null) {
                append("\n\n---\n## Auto-Audit & Validation Compilation (${audited.modelUsed})\n")
                append(audited.text)
            }
        }

        // 5. Sauvegarde des artefacts dans Download/LayaOmni/Skills/
        val slug = req.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(28).ifBlank { "projet" }
        val projDir = File(storageGuard.skillsDir, "Code_${slug}_${System.currentTimeMillis() / 1000}").apply { mkdirs() }
        val createdFiles = mutableListOf<File>()
        val mdFile = File(projDir, "README_BUILD.md").apply { writeText(finalMd, Charsets.UTF_8) }
        createdFiles += mdFile

        extractCodeBlocks(audited?.text ?: draft.text).forEachIndexed { idx, (lang, code) ->
            val ext = extensionFor(lang, profile.language)
            val fName = if (lang.lowercase() in setOf("sh", "bash", "makefile")) "build_and_test_${idx + 1}.sh" else "main_${idx + 1}.$ext"
            val f = File(projDir, fName).apply { writeText(code, Charsets.UTF_8) }
            createdFiles += f
        }

        Result.success(PolyglotCoderResult("Codeur Polyglotte (${profile.language})", finalMd, createdFiles, draft.modelUsed))
    }

    /**
     * ZÉRO mot-clé (2026-12-09) : le profil n'est plus choisi par
     * comptage de mots-clés mais par le SENS de la demande — un appel
     * JSON léger au modèle (local ou cloud selon le mode). Repli :
     * le premier profil du catalogue.
     */
    /**
     * Le modèle juge sémantiquement si la demande de code manque
     * d'une cible technique (langage, plateforme, matériel, objectif
     * précis) pour coder directement. En cas d'échec de l'appel, la
     * demande est traitée directement (jamais bloquée).
     */
    private suspend fun isUnderspecified(req: String): Boolean {
        val prompt = "Cette demande de code manque-t-elle d'une cible technique (langage, plateforme, matériel, objectif précis) pour coder directement ? JSON strict sur une seule ligne : {\"underspecified\": true, \"missing\": \"...\"}\nDemande : ${req.take(600)}"
        val raw = runCatching {
            aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0).getOrNull()?.text.orEmpty()
        }.getOrNull().orEmpty()
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return false
        return runCatching {
            json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject["underspecified"]?.jsonPrimitive?.booleanOrNull
        }.getOrNull() == true
    }

    private suspend fun detectProfile(q: String): LanguageRepoProfile {
        val names = catalog.map { it.language }
        val prompt = "Choisis le profil de langage le plus adapté à cette demande parmi : ${names.joinToString(", ")}. JSON strict sur une seule ligne : {\"profile\": \"<nom exact du profil>\"}\nDemande : ${q.take(600)}"
        val raw = runCatching {
            aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0).getOrNull()?.text.orEmpty()
        }.getOrNull().orEmpty()
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        val picked = if (s >= 0 && e > s) {
            runCatching { json.parseToJsonElement(raw.substring(s, e + 1)).jsonObject["profile"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        } else null
        return catalog.firstOrNull { it.language == picked } ?: catalog.first()
    }

    private fun buildQuestionnaireMarkdown(profile: LanguageRepoProfile?, partial: String = ""): String = buildString {
        append("### Avant de coder, réponds en une seule phrase avec ces 4 infos :\n")
        if (partial.isNotBlank()) append("*(Demande initiale : « $partial »)*\n\n")
        append("1. **Langage / Standard** : ex. C POSIX, C++20, Python, Rust, Kotlin, Bash...\n")
        append("2. **Cible (Hardware / OS / CPU)** : ex. STM32F4, ESP32-S3, Linux x86_64, Android ARM64...\n")
        append("3. **Numéro de série / Réf produit** *(optionnel)* : ex. `Serial: RaspberryPi-5` ou `SN: STM32F407VG` (je chercherai automatiquement la liste des composants sur Internet !)\n")
        append("4. **Objectif & Spécifications** : entrées/sorties, protocole (I2C/CAN/HTTP), contraintes temps réel.\n\n")
        if (profile != null) {
            append("**Dépôts prêts pour ${profile.language}** : ${profile.repos.joinToString(", ")}\n")
        } else {
            append("**Dépôts intégrés** :\n")
            catalog.forEach { append("- **${it.language}** : ${it.repos.joinToString(", ")}\n") }
        }
        append("\n*Exemple prêt à copier :* `C POSIX | Cible: Linux ARM64 | Serial: STM32F407VG | Lire capteur I2C, filtrer moyenne glissante, Makefile + test unitaire`")
    }

    private fun lookupHardwareSpecs(query: String): String = runCatching {
        val url = "https://html.duckduckgo.com/html/?q=${URLEncoder.encode("$query datasheet hardware specifications cpu pinout", "UTF-8")}"
        val html = http.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()).execute().use {
            if (it.isSuccessful) it.body?.string().orEmpty() else ""
        }
        if (html.isBlank()) return@runCatching "Recherche web indisponible (hors-ligne)."
        val doc = Jsoup.parse(html)
        val snippets = doc.select(".result__snippet, .result__title").take(8).map { it.text().trim() }.filter { it.isNotBlank() }
        if (snippets.isEmpty()) "Aucun composant trouvé en ligne pour '$query'."
        else snippets.joinToString("\n") { "- $it" }.take(2200)
    }.getOrElse { "Erreur recherche hardware : ${it.message}" }

    private fun fetchGitHubReposContext(profile: LanguageRepoProfile, query: String): String {
        val pat = vault.getGithubPat()
        val sb = StringBuilder()
        val queryTokens = query.lowercase().replace(Regex("[^a-z0-9]+"), " ").split(Regex("\\s+")).filter { it.length >= 3 }

        for (repo in profile.repos.take(3)) {
            val treeReq = Request.Builder()
                .url("https://api.github.com/repos/$repo/git/trees/HEAD?recursive=1")
                .header("Accept", "application/vnd.github+json")
                .apply { if (pat.isNotBlank()) header("Authorization", "Bearer $pat") }
                .build()

            val treeBody = runCatching {
                http.newCall(treeReq).execute().use { if (it.isSuccessful) it.body?.string() else null }
            }.getOrNull()

            if (treeBody == null) {
                sb.append("- Repo `$repo` (arbre indisponible/rate-limit, appliquer les standards officiels de ce dépôt)\n")
                continue
            }

            val paths = runCatching {
                json.parseToJsonElement(treeBody).jsonObject["tree"]?.jsonArray.orEmpty()
                    .mapNotNull { el ->
                        val o = el.jsonObject
                        if (o["type"]?.jsonPrimitive?.content == "blob") o["path"]?.jsonPrimitive?.content else null
                    }
            }.getOrDefault(emptyList())

            sb.append("### Dépôt `$repo` (${paths.size} fichiers)\n")
            sb.append("Arborescence clé : ").append(paths.take(25).joinToString(", ")).append("\n")

            val interesting = paths.filter { p ->
                val low = p.lowercase()
                low.endsWith("makefile") || low.endsWith("cmakelists.txt") || low.endsWith("cargo.toml") ||
                    low.endsWith("readme.md") || queryTokens.any { it in low }
            }.ifEmpty {
                paths.filter { p -> p.endsWith(".c") || p.endsWith(".h") || p.endsWith(".py") || p.endsWith(".sh") || p.endsWith(".rs") || p.endsWith(".kt") }
            }.take(2)

            for (filePath in interesting) {
                val rawUrl = "https://raw.githubusercontent.com/$repo/HEAD/$filePath"
                val content = runCatching {
                    http.newCall(Request.Builder().url(rawUrl).build()).execute().use { if (it.isSuccessful) it.body?.string() else null }
                }.getOrNull()
                if (!content.isNullOrBlank()) {
                    sb.append("Extrait `$repo/$filePath`:\n```\n${content.take(1200)}\n```\n")
                }
            }
        }
        return sb.toString().take(9000)
    }

    private fun extractCodeBlocks(md: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val fence = "```"
        var i = 0
        while (i < md.length) {
            val s = md.indexOf(fence, i); if (s < 0) break
            val e = md.indexOf(fence, s + 3); if (e < 0) break
            val block = md.substring(s + 3, e)
            val nl = block.indexOf('\n')
            val lang = if (nl >= 0) block.substring(0, nl).trim() else "txt"
            val code = if (nl >= 0) block.substring(nl + 1).trim() else block.trim()
            if (code.length > 20) out += lang to code
            i = e + 3
        }
        return out
    }

    private fun extensionFor(lang: String, fallbackLang: String): String = when (lang.lowercase()) {
        "c" -> "c"
        "cpp", "c++" -> "cpp"
        "python", "py" -> "py"
        "rust", "rs" -> "rs"
        "go", "golang" -> "go"
        "kotlin", "kt" -> "kt"
        "sh", "bash", "posix" -> "sh"
        "typescript", "ts" -> "ts"
        "javascript", "js" -> "js"
        "sql" -> "sql"
        else -> if ("C /" in fallbackLang) "c" else "txt"
    }
}
