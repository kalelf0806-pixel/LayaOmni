package com.bennoura.laya.skills.core

import android.util.Xml
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.RoutableToolSpec
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.SkillDao
import com.bennoura.laya.core.db.SkillEntity
import com.bennoura.laya.core.storage.StorageGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.net.URLEncoder

@Serializable
data class FunnelQuestion(
    val id: String = "",
    val level: String = "MACRO",
    val question: String = "",
    val options: List<String> = emptyList(),
    val allowMultiple: Boolean = false
)

@Serializable
data class SkillFunnelStepResult(
    val stageSummary: String = "",
    val readyToBuild: Boolean = false,
    val questions: List<FunnelQuestion> = emptyList(),
    val synthesizedSpecPrompt: String = ""
)

@Serializable
private data class SynthesizedSkillPayload(
    val mode: String = "SKILL_ONLY",
    val id: String,
    val name: String,
    val domain: String,
    val description: String,
    val keywords: List<String>,
    val skillMarkdown: String = "",
    val mcpToolsJson: String = "",
    val steps: List<DynamicWorkflowStep> = emptyList()
)

class DynamicSkillFactory(
    private val aiRouter: UnifiedAiRouter,
    private val skillDao: SkillDao,
    private val storageGuard: StorageGuard
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /**
     * Rechargement a chaud depuis Download/LayaOmni/Skills/<dossier>/ :
     * toute modification de SKILL.md ou mcp_connector.json (ou ajout d'un nouveau dossier) est
     * recuperee instantanement dans la base Room sans recompiler l'application.
     */
    suspend fun syncSkillsFromDisk(): Int = withContext(Dispatchers.IO) {
        val root = storageGuard.skillsDir
        if (!root.exists()) return@withContext 0
        var synced = 0
        root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            val skillMd = File(dir, "SKILL.md")
            val mcpFile = File(dir, "mcp_connector.json")
            if (!skillMd.exists() && !mcpFile.exists()) return@forEach

            val mdText = if (skillMd.exists()) skillMd.readText(Charsets.UTF_8) else ""
            val mcpText = if (mcpFile.exists()) mcpFile.readText(Charsets.UTF_8) else ""
            val cleanId = dir.name.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
            if (cleanId.isBlank()) return@forEach

            val lines = mdText.lines()
            val detectedMode = Regex("""MODE\s+D[ÉE]TECT[ÉE]\s*:\s*([A-Z_]+)""", RegexOption.IGNORE_CASE)
                .find(mdText)?.groupValues?.getOrNull(1)?.uppercase() ?: if (mcpFile.exists()) "MCP_ONLY" else "SKILL_ONLY"
            val title = lines.firstOrNull { it.trimStart().startsWith("# ") }
                ?.removePrefix("#")?.trim()?.takeIf { it.isNotBlank() } ?: cleanId
            val domain = Regex("""^(?:Domain|Domaine|Cat[ée]gorie)\s*:\s*(.+)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
                .find(mdText)?.groupValues?.getOrNull(1)?.trim()
                ?: if (detectedMode == "MCP_ONLY") "Connecteurs & MCP" else "Personnalisé"
            val kw = Regex("""^(?:Keywords|Mots-cl[ée]s)\s*:\s*(.+)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
                .find(mdText)?.groupValues?.getOrNull(1)?.trim()?.replace(",", "|")
                ?: "$cleanId|${title.lowercase()}"
            val defArg = Regex("""^(?:Default|DefaultArg)\s*:\s*(.+)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
                .find(mdText)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val descLine = lines.firstOrNull { ln ->
                val t = ln.trim()
                t.isNotBlank() && !t.startsWith("#") && !t.startsWith("MODE ") &&
                    !Regex("""^(Domain|Domaine|Keywords|Mots-cl[ée]s|Default|DefaultArg)\s*:""", RegexOption.IGNORE_CASE).containsMatchIn(t)
            }.orEmpty().take(180)

            val parsedSpec = if (mcpText.isNotBlank()) {
                runCatching { json.decodeFromString<DynamicWorkflowSpec>(mcpText) }.getOrNull()
                    ?.takeIf { it.steps.isNotEmpty() }
            } else null

            val existing = skillDao.getById(cleanId)
            val workflowStr = when {
                parsedSpec != null -> json.encodeToString(parsedSpec)
                existing?.workflowJson != null -> existing.workflowJson
                mdText.isNotBlank() -> json.encodeToString(
                    DynamicWorkflowSpec(
                        mode = detectedMode,
                        steps = listOf(
                            DynamicWorkflowStep(
                                type = "LLM_TRANSFORM",
                                promptTemplate = "Applique strictement les instructions de ce SKILL.md :\n$mdText\n\nDemande utilisateur : {{input}}"
                            )
                        )
                    )
                )
                else -> null
            }

            val displayName = if ("[" in title) title else "$title [$detectedMode]"
            val entity = SkillEntity(
                id = cleanId,
                name = displayName,
                domain = domain,
                description = "MODE DÉTECTÉ : $detectedMode — ${descLine.ifBlank { existing?.description.orEmpty() }}",
                keywords = kw.lowercase(),
                defaultArg = defArg.ifBlank { existing?.defaultArg.orEmpty() },
                isNative = false,
                isDynamic = true,
                workflowJson = workflowStr,
                offlineCapable = existing?.offlineCapable ?: false,
                usageCount = existing?.usageCount ?: 0
            )
            skillDao.upsert(entity)
            synced++
        }
        synced
    }

    suspend fun createSkillFromIntent(userDescription: String): Result<SkillEntity> = withContext(Dispatchers.IO) {
        val prompt = """
Tu es la Skill & Connector Factory autonome de LayaOmni (100% Android, sans Termux).

## Règle de génération (Routage)
Avant toute génération, classe la demande dans l'un de ces 3 modes :
1. **SKILL_ONLY** : Aucun nouvel accès externe, API, base ou connecteur requis. Uniquement des instructions/workflows.
2. **MCP_ONLY** : L'utilisateur demande un connecteur technique pur ou des outils atomiques (REST API, GitHub, RSS, SQLite, Webhook) sans workflow métier complexe.
3. **SKILL_AND_MCP** : La tâche exige un accès technique externe (via Connecteur/MCP) ET une procédure stricte d'enchaînement, de vérification ou de mise en forme (via Skill).

Connecteurs natifs Android disponibles pour "steps" (exécutables directement dans l'APK) :
- "HTTP_GET" : target = URL avec {{input}} ou {{prev}}
- "HTTP_POST_JSON" : target = URL, bodyTemplate = JSON avec {{input}} et {{prev}}
- "RSS_FEED" : target = URL flux RSS/Atom (ex: https://export.arxiv.org/rss/cs.AI ou {{input}})
- "GITHUB_API" : target = endpoint relatif (ex: repos/{{input}}/releases ou search/repositories?q={{input}})
- "WEB_SEARCH" : target = requête Web avec {{input}} ou {{prev}} (retourne résultats Web frais)
- "SQLITE_READ" : target = "memory" ou "medical", promptTemplate = requête mots-clés {{input}}
- "MEMORY_WRITE" : target = domaine_memoire (ex: Agriculture, Veille, Projet), promptTemplate = résumé structuré à mémoriser {{prev}}
- "CALL_NATIVE" : target = web_scrape|ping_diag|weather_now|job_radar|imap_sync|medical_fts_lookup|polyglot_coder|elephant_goldfish|storage_cleaner|device_health
- "LLM_TRANSFORM" : promptTemplate = consigne utilisant {{input}} et {{prev}}

Réponds STRICTEMENT en JSON valide :
{
  "mode": "SKILL_ONLY|MCP_ONLY|SKILL_AND_MCP",
  "id": "snake_case",
  "name": "Nom court",
  "domain": "Catégorie",
  "description": "1 phrase claire",
  "keywords": ["mot1", "mot2"],
  "skillMarkdown": "MODE DÉTECTÉ : [MODE]\\n\\n# Nom\\n...",
  "mcpToolsJson": "{\"mode\":\"MCP_ONLY\",\"steps\":[...]}",
  "steps": [{"type": "GITHUB_API|HTTP_GET|HTTP_POST_JSON|RSS_FEED|SQLITE_READ|CALL_NATIVE|LLM_TRANSFORM", "target": "", "promptTemplate": "", "bodyTemplate": ""}]
}

DEMANDE UTILISATEUR : "$userDescription"
""".trimIndent()

        val resp = aiRouter.generate(prompt, mode = AiMode.HIGH_QUALITY, jsonOutput = true, temperature = 0.15)
            .getOrElse { return@withContext Result.failure(it) }
        val rawJson = resp.text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
        val parsed = runCatching { json.decodeFromString<SynthesizedSkillPayload>(rawJson) }
            .getOrElse { return@withContext Result.failure(IllegalStateException("Échec parsing Factory : ${it.message}")) }

        val cleanMode = when (parsed.mode.uppercase().trim()) {
            "MCP_ONLY", "SKILL_AND_MCP", "SKILL_ONLY" -> parsed.mode.uppercase().trim()
            else -> "SKILL_ONLY"
        }
        val cleanId = parsed.id.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifBlank { "custom_${System.currentTimeMillis() / 1000}" }
        val outDir = File(storageGuard.skillsDir, cleanId).apply { mkdirs() }

        val mdHeader = "MODE DÉTECTÉ : $cleanMode"
        val mdBody = parsed.skillMarkdown.ifBlank {
            "$mdHeader\n\n# ${parsed.name}\nDomaine: ${parsed.domain}\nMots-clés: ${parsed.keywords.joinToString(", ")}\n\n${parsed.description}\n\n## Étapes\n" +
                parsed.steps.joinToString("\n") { "- **${it.type}** : ${it.target} ${it.promptTemplate}".trim() }
        }.let { if (it.startsWith("MODE DÉTECTÉ")) it else "$mdHeader\n\n$it" }
        File(outDir, "SKILL.md").writeText(mdBody, Charsets.UTF_8)

        val wfSpec = DynamicWorkflowSpec(cleanMode, parsed.steps)
        if (cleanMode == "MCP_ONLY" || cleanMode == "SKILL_AND_MCP") {
            File(outDir, "mcp_connector.json").writeText(json.encodeToString(wfSpec), Charsets.UTF_8)
        }

        val entity = SkillEntity(
            id = cleanId,
            name = "${parsed.name.ifBlank { cleanId }} [$cleanMode]",
            domain = parsed.domain.ifBlank { if (cleanMode == "MCP_ONLY") "Connecteurs & MCP" else "Personnalisé" },
            description = "$mdHeader — ${parsed.description}",
            keywords = parsed.keywords.joinToString("|") { it.trim().lowercase() },
            isNative = false,
            isDynamic = true,
            workflowJson = json.encodeToString(wfSpec)
        )
        skillDao.upsert(entity)
        Result.success(entity)
    }

    suspend fun evaluateSkillFunnelStep(transcript: String): Result<SkillFunnelStepResult> = withContext(Dispatchers.IO) {
        val prompt = """
Tu es l'Architecte Cognitif de LayaOmni (méthode Éléphant-Poisson Rouge en entonnoir Macro -> Micro).
Analyse la demande et les réponses déjà fournies par l'utilisateur pour concevoir un outil sur mesure.
RÈGLES :
- Ne te limite JAMAIS arbitrairement sur le nombre de questions : pose TOUTES les questions pertinentes nécessaires pour éliminer 100 % des ambiguïtés (d'abord MACRO : objectif global, entrées/caméra/fichiers, sources Web/BDD, persistance mémoire ; puis MICRO : format exact, règles métiers, cas limites, seuils, actions).
- Pour chaque question, propose des choix concrets ("options") affichables sous forme de boutons radio/puces cliquables (tout en laissant l'utilisateur ajouter une précision libre).
- Si et seulement si tu as cerné intégralement le besoin aux niveaux Macro et Micro sans aucune zone d'ombre, mets "readyToBuild": true et remplis "synthesizedSpecPrompt" avec le cahier des charges complet.

Réponds STRICTEMENT en JSON valide :
{
  "stageSummary": "Synthèse de ce qui est déjà compris et du palier actuel (Macro ou Micro)",
  "readyToBuild": false,
  "questions": [
    {"id": "q1", "level": "MACRO|MICRO", "question": "...", "options": ["Choix A", "Choix B", "Choix C"], "allowMultiple": false}
  ],
  "synthesizedSpecPrompt": ""
}

HISTORIQUE DU CADRAGE :
$transcript
""".trimIndent()
        val resp = aiRouter.generate(prompt, mode = AiMode.HIGH_QUALITY, jsonOutput = true, temperature = 0.2)
            .getOrElse { return@withContext Result.failure(it) }
        val rawJson = resp.text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
        runCatching { json.decodeFromString<SkillFunnelStepResult>(rawJson) }
    }

    suspend fun modifySkillFromIntent(skillIdOrName: String, userFeedback: String): Result<SkillEntity> = withContext(Dispatchers.IO) {
        val all = skillDao.getAllSnapshot().filter { it.isDynamic }
        val target = all.firstOrNull {
            it.id.equals(skillIdOrName.trim(), true) || it.name.contains(skillIdOrName.trim(), true) || skillIdOrName.contains(it.id, true)
        } ?: all.maxByOrNull { it.usageCount }
        ?: return@withContext Result.failure(IllegalStateException("Aucun outil dynamique trouvé à modifier."))
        val curDir = File(storageGuard.skillsDir, target.id)
        val curMd = File(curDir, "SKILL.md").takeIf { it.exists() }?.readText(Charsets.UTF_8).orEmpty()
        val editReq = "Modifie l'outil existant '${target.name}' (id: ${target.id}).\nSKILL.md ACTUEL:\n$curMd\nWORKFLOW ACTUEL:\n${target.workflowJson.orEmpty()}\nMODIFICATION DEMANDÉE:\n$userFeedback"
        createSkillFromIntent(editReq)
    }
}

class SkillRegistry(private val skillDao: SkillDao, private val aiRouter: UnifiedAiRouter, nativeList: List<NativeSkill>) {
    private val nativeMap = nativeList.associateBy { it.id }
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun executeSkillById(skillId: String, input: String, ctx: SkillContext): SkillResult {
        val entity = skillDao.getById(skillId) ?: return SkillResult.Error("Skill '$skillId' introuvable.")
        skillDao.incrementUsage(skillId)
        if (entity.isNative && nativeMap.containsKey(skillId)) return nativeMap.getValue(skillId).execute(input, ctx)
        if (!entity.workflowJson.isNullOrBlank()) return executeDynamicWorkflow(entity, input, ctx)
        val sys = "Tu exécutes le skill '${entity.name}' (${entity.domain}). Rôle : ${entity.description}. Réponds directement en Markdown structuré."
        return aiRouter.generate(input.ifBlank { "Donne un plan d'action ou exemple concret pour ce skill." }, systemInstruction = sys, mode = AiMode.FAST_ECONOMY)
            .fold(onSuccess = { SkillResult.Markdown(entity.name, it.text, it.modelUsed) }, onFailure = { SkillResult.Error(it.message ?: "Erreur IA") })
    }

    suspend fun routeAndExecute(query: String, ctx: SkillContext): SkillResult {
        val allSkills = skillDao.getAllSnapshot()
        val routable = allSkills.filter { it.isNative || it.isDynamic }.map {
            RoutableToolSpec(it.id, it.name, it.description)
        }
        val res = aiRouter.generate(query, mode = AiMode.FAST_ECONOMY, routableTools = routable, enableOrchestrator = true)
        return res.fold(
            onSuccess = { r ->
                if (!r.skillDispatchId.isNullOrBlank()) executeSkillById(r.skillDispatchId, query, ctx)
                else SkillResult.Markdown("Assistant Laya", r.text, r.modelUsed)
            },
            onFailure = { SkillResult.Error(it.message ?: "Erreur IA") }
        )
    }

    private suspend fun executeDynamicWorkflow(entity: SkillEntity, input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val spec = runCatching { json.decodeFromString<DynamicWorkflowSpec>(entity.workflowJson!!) }
            .getOrElse { return@withContext SkillResult.Error("Workflow invalide.") }
        var prev = input
        var lastModel: String? = null
        val modeBanner = if (spec.mode.isNotBlank()) "MODE DÉTECTÉ : ${spec.mode}\n\n" else ""

        for (step in spec.steps) {
            when (step.type.uppercase()) {
                "CALL_NATIVE" -> when (val res = nativeMap[step.target]?.execute(prev, ctx)) {
                    is SkillResult.Markdown -> { prev = res.content; lastModel = res.modelUsed }
                    is SkillResult.Files -> prev = "${res.message}\n${res.paths.joinToString("\n")}"
                    is SkillResult.Error -> return@withContext res
                    null -> return@withContext SkillResult.Error("Primitive inconnue: ${step.target}")
                }
                "HTTP_GET" -> {
                    val url = step.target.replace("{{input}}", URLEncoder.encode(input, "UTF-8"))
                        .replace("{{prev}}", URLEncoder.encode(prev.take(200), "UTF-8"))
                        .let { if (it.startsWith("http")) it else input.trim() }
                    prev = runCatching {
                        ctx.http.newCall(Request.Builder().url(url).header("User-Agent", "LayaOmni-Connector/1.0").build()).execute().use {
                            if (!it.isSuccessful) error("HTTP ${it.code}")
                            val raw = it.body?.string().orEmpty()
                            if (raw.trimStart().startsWith("<")) Jsoup.parse(raw).text().take(10_000) else raw.take(10_000)
                        }
                    }.getOrElse { return@withContext SkillResult.Error("HTTP_GET : ${it.message}") }
                }
                "HTTP_POST_JSON" -> {
                    val url = step.target.replace("{{input}}", input.trim())
                    val bodyStr = step.bodyTemplate.ifBlank { """{"query":{{input}}}""" }
                        .replace("{{input}}", JsonPrimitive(input).toString())
                        .replace("{{prev}}", JsonPrimitive(prev.take(4000)).toString())
                    prev = runCatching {
                        ctx.http.newCall(
                            Request.Builder().url(url)
                                .header("User-Agent", "LayaOmni-Connector/1.0")
                                .post(bodyStr.toRequestBody("application/json".toMediaType()))
                                .build()
                        ).execute().use {
                            if (!it.isSuccessful) error("HTTP ${it.code}")
                            it.body?.string().orEmpty().take(10_000)
                        }
                    }.getOrElse { return@withContext SkillResult.Error("HTTP_POST_JSON : ${it.message}") }
                }
                "RSS_FEED" -> {
                    val feedUrl = input.trim().takeIf { it.startsWith("http") } ?: step.target
                    prev = runCatching {
                        val xml = ctx.http.newCall(Request.Builder().url(feedUrl).header("User-Agent", "LayaOmni-RSS/1.0").build())
                            .execute().use { if (!it.isSuccessful) error("HTTP ${it.code}"); it.body?.string().orEmpty() }
                        val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
                        val items = mutableListOf<String>()
                        var inEntry = false; var tag = ""; var title = ""; var link = ""; var desc = ""
                        var ev = parser.eventType
                        while (ev != XmlPullParser.END_DOCUMENT && items.size < 15) {
                            when (ev) {
                                XmlPullParser.START_TAG -> {
                                    tag = parser.name
                                    if (tag == "item" || tag == "entry") { inEntry = true; title = ""; link = ""; desc = "" }
                                }
                                XmlPullParser.TEXT -> if (inEntry) when (tag) {
                                    "title" -> title += parser.text
                                    "link" -> if (link.isBlank()) link += parser.text
                                    "description", "summary" -> desc += parser.text
                                }
                                XmlPullParser.END_TAG -> if ((parser.name == "item" || parser.name == "entry") && inEntry) {
                                    inEntry = false
                                    val cleanD = Jsoup.parse(desc).text().take(200)
                                    items += "- **${title.trim()}**\n  ${cleanD}${if (link.isNotBlank()) " ($link)" else ""}"
                                }
                            }
                            ev = parser.next()
                        }
                        items.joinToString("\n").ifBlank { "Flux vide : $feedUrl" }
                    }.getOrElse { return@withContext SkillResult.Error("RSS_FEED : ${it.message}") }
                }
                "GITHUB_API" -> {
                    val q = input.trim()
                    val ep = when {
                        step.target.contains("{{input}}") -> step.target.replace("{{input}}", q)
                        "/" in q && " " !in q -> "repos/$q"
                        else -> "search/repositories?q=${URLEncoder.encode(q.ifBlank { "android kotlin" }, "UTF-8")}&per_page=8"
                    }.trimStart('/')
                    val pat = ctx.vault?.getGithubPat().orEmpty()
                    prev = runCatching {
                        val rq = Request.Builder()
                            .url("https://api.github.com/$ep")
                            .header("Accept", "application/vnd.github+json")
                            .apply { if (pat.isNotBlank()) header("Authorization", "Bearer $pat") }
                            .build()
                        ctx.http.newCall(rq).execute().use {
                            if (!it.isSuccessful) error("GitHub HTTP ${it.code}")
                            it.body?.string().orEmpty().take(12_000)
                        }
                    }.getOrElse { return@withContext SkillResult.Error("GITHUB_API : ${it.message}") }
                }
                "WEB_SEARCH" -> {
                    val q = step.target.ifBlank { "{{input}}" }.replace("{{input}}", input).replace("{{prev}}", prev.take(120))
                    prev = aiRouter.fetchFreeWebContext(q).ifBlank { "Aucun résultat Web pour '$q'." }
                }
                "MEMORY_WRITE" -> {
                    val dom = step.target.ifBlank { entity.domain }
                    val contentToSave = step.promptTemplate.ifBlank { "{{prev}}" }.replace("{{input}}", input).replace("{{prev}}", prev.take(2500))
                    ctx.memoryVault?.addTrace(domaine = dom, entites = input.take(80), motsCles = "${entity.id}, ${input.take(60)}", liensAssoc = "", statut = "ACTIF", valence = 4, sourceRef = "Outil: ${entity.name}", contenu = contentToSave)
                    runCatching {
                        val fichesDir = File(File(ctx.storageGuard.skillsDir, entity.id), "fiches").apply { mkdirs() }
                        val safeSlug = input.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(40).ifBlank { "fiche" }
                        File(fichesDir, "${safeSlug}_${System.currentTimeMillis() / 1000}.md").writeText("# ${input.take(80)}\n\n$contentToSave", Charsets.UTF_8)
                    }
                }
                "SQLITE_READ" -> {
                    val q = input.ifBlank { step.promptTemplate }
                    prev = when (step.target.lowercase()) {
                        "memory", "memoire" -> {
                            val traces = ctx.memoryVault?.recallRelevant(q, limit = 8, maxChars = Int.MAX_VALUE).orEmpty()
                            ctx.memoryVault?.formatForPrompt(traces, Int.MAX_VALUE).orEmpty().ifBlank { "Aucun souvenir trouvé pour '$q'." }
                        }
                        else -> {
                            val dbPath = ctx.vault?.getMedicalDbPath() ?: "/storage/emulated/0/Download/BDDs/medical_fts.db"
                            ctx.offlineReader?.searchDatabase(dbPath, q, 4)?.getOrElse { "Erreur SQLite : ${it.message}" } ?: "Lecteur indisponible."
                        }
                    }
                }
                "LLM_TRANSFORM" -> {
                    val r = aiRouter.generate(
                        step.promptTemplate.replace("{{input}}", input).replace("{{prev}}", prev.take(14_000)),
                        mode = AiMode.FAST_ECONOMY
                    ).getOrElse { return@withContext SkillResult.Error("LLM : ${it.message}") }
                    prev = r.text; lastModel = r.modelUsed
                }
            }
        }
        SkillResult.Markdown(entity.name, modeBanner + prev, lastModel)
    }
}
