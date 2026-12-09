package com.bennoura.laya.skills.core

import android.util.Xml
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.RoutableToolSpec
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.SkillDao
import com.bennoura.laya.core.db.SkillEntity
import com.bennoura.laya.core.security.SsrfUrlValidator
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

data class SkillValidation(val ok: Boolean, val errors: List<String>)

/**
 * ÉTAPE 3 (Option A) — Fabrique de compétences dynamiques, avec staging.
 *
 * RÈGLE 5 : une compétence générée ou déposée n'est JAMAIS activée ni
 * exécutée en production sans staging, validation technique, contrôle
 * anti-SSRF et approbation explicite.
 *
 * - [createSkillFromIntent] et [modifySkillFromIntent] écrivent dans
 *   `Sandbox/Staging/<id>/` avec un manifeste JSON (statut, version,
 *   provenance, type) et ne touchent PLUS à Room.
 * - [syncSkillsFromDisk] ne met PLUS en Room un dossier déposé dans
 *   `Skills/` : il le DÉPLACE en staging (statut DRAFT). Les compétences
 *   déjà en Room avant l'Étape 3 sont "grand-père" : elles reçoivent un
 *   manifeste APPROVED en production, sans changer de comportement.
 * - [approveSkill] est le seul chemin vers la production : re-validation,
 *   déplacement staging → `Skills/`, puis upsert Room.
 * - [rejectSkill] refuse l'activation en gardant la trace en staging.
 * - [listStagedSkills] / [getStagedSkill] alimentent l'écran d'approbation.
 *
 * L'entité retournée par [createSkillFromIntent] / [modifySkillFromIntent]
 * est une compétence EN STAGING (pas encore active) : l'interface doit
 * l'annoncer comme telle, jamais comme « créée et activée ».
 */
class DynamicSkillFactory(
    private val aiRouter: UnifiedAiRouter,
    private val skillDao: SkillDao,
    private val storageGuard: StorageGuard,
    private val ssrfValidator: SsrfUrlValidator = SsrfUrlValidator(null)
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val staging = SkillStagingStore(storageGuard)

    // ------------------------------------------------------------------
    // Staging : lecture, approbation, rejet
    // ------------------------------------------------------------------

    fun listStagedSkills(): List<StagedSkill> = staging.listStaged()

    fun getStagedSkill(id: String): StagedSkill? = staging.readStaged(id)

    suspend fun approveSkill(id: String): Result<SkillEntity> = withContext(Dispatchers.IO) {
        val staged = staging.readStaged(id)
            ?: return@withContext Result.failure(IllegalStateException("Aucune compétence en staging : $id"))
        val spec = staged.mcpJson?.let { runCatching { json.decodeFromString<DynamicWorkflowSpec>(it) }.getOrNull() }
        val validation = validateStagedSkill(staged.manifest, spec, staged.skillMarkdown)
        if (!validation.ok) {
            staging.writeStaged(
                staged.manifest.copy(status = SkillStatus.VALIDATION_FAILED, validationErrors = validation.errors, updatedAt = System.currentTimeMillis()),
                staged.skillMarkdown, staged.mcpJson
            )
            return@withContext Result.failure(
                IllegalStateException("Validation échouée : ${validation.errors.joinToString("; ")}")
            )
        }
        val existing = skillDao.getById(id)
        val mode = when (staged.manifest.kind) {
            SkillKind.CONNECTOR -> "MCP_ONLY"
            SkillKind.WORKFLOW -> "SKILL_AND_MCP"
            else -> "SKILL_ONLY"
        }
        val workflowStr = staged.mcpJson ?: json.encodeToString(
            DynamicWorkflowSpec(
                mode = mode,
                steps = listOf(
                    DynamicWorkflowStep(
                        type = "LLM_TRANSFORM",
                        promptTemplate = "Applique strictement les instructions de ce SKILL.md :\n${staged.skillMarkdown}\n\nDemande utilisateur : {{input}}"
                    )
                )
            )
        )
        val entity = SkillEntity(
            id = id,
            name = "${staged.manifest.name.ifBlank { id }} [$mode]",
            domain = staged.manifest.domain.ifBlank { "Personnalisé" },
            description = staged.manifest.description,
            keywords = existing?.keywords ?: id,
            defaultArg = existing?.defaultArg.orEmpty(),
            isNative = false,
            isDynamic = true,
            workflowJson = workflowStr,
            offlineCapable = existing?.offlineCapable ?: false,
            usageCount = existing?.usageCount ?: 0
        )
        if (!staging.moveStagedToProduction(id, staged.manifest.copy(version = staged.manifest.version))) {
            return@withContext Result.failure(IllegalStateException("Déplacement staging → production impossible (stockage non prêt ?)."))
        }
        skillDao.upsert(entity)
        Result.success(entity)
    }

    /** Refuse l'activation : la compétence reste en staging, marquée REJECTED (traçable). */
    fun rejectSkill(id: String, reason: String): Boolean {
        val staged = staging.readStaged(id) ?: return false
        return staging.writeStaged(
            staged.manifest.copy(
                status = SkillStatus.REJECTED,
                validationErrors = listOf(reason.ifBlank { "Rejeté par l'utilisateur." }),
                updatedAt = System.currentTimeMillis()
            ),
            staged.skillMarkdown, staged.mcpJson
        )
    }

    /** Suppression définitive d'une compétence en staging. */
    fun deleteStagedSkill(id: String): Boolean = staging.deleteStaged(id)

    // ------------------------------------------------------------------
    // Validation technique (avant toute approbation)
    // ------------------------------------------------------------------

    fun validateStagedSkill(manifest: SkillManifest, spec: DynamicWorkflowSpec?, skillMarkdown: String): SkillValidation {
        val errors = mutableListOf<String>()
        if (!Regex("^[a-z0-9_]+$").matches(manifest.id)) errors += "Identifiant invalide : ${manifest.id}"
        if (manifest.name.isBlank()) errors += "Nom manquant"
        if (manifest.description.isBlank()) errors += "Description manquante"
        // Aucun secret ne doit figurer dans le SKILL.md.
        val secretRx = Regex(
            """(?i)(api[_-]?key\s*[:=]\s*\S{8,}|sk-[A-Za-z0-9]{8,}|Bearer\s+\S{10,}|password\s*[:=]\s*\S+|token\s*[:=]\s*\S{16,})"""
        )
        if (secretRx.containsMatchIn(skillMarkdown)) errors += "Secret détecté dans SKILL.md (clé/token) : à retirer"
        if (manifest.kind == SkillKind.WORKFLOW || manifest.kind == SkillKind.CONNECTOR) {
            if (spec == null) errors += "Workflow manquant (mcp_connector.json invalide ou absent)"
            else validateSpec(spec, errors)
        } else if (spec != null) {
            validateSpec(spec, errors)
        }
        return SkillValidation(errors.isEmpty(), errors)
    }

    private fun validateSpec(spec: DynamicWorkflowSpec, errors: MutableList<String>) {
        if (spec.steps.isEmpty()) errors += "Workflow sans étape"
        for ((idx, step) in spec.steps.withIndex()) {
            val type = step.type.uppercase()
            if (type !in ALLOWED_WORKFLOW_STEP_TYPES) {
                errors += "Étape $idx : type non autorisé ($type)"
                continue
            }
            when (type) {
                "HTTP_GET", "HTTP_POST_JSON", "RSS_FEED" -> {
                    val target = step.target.trim()
                    if (target.isBlank()) errors += "Étape $idx ($type) : URL cible manquante"
                    else if (target == "{{input}}" || target == "{{prev}}") {
                        // URL fournie à l'exécution : le verrou anti-SSRF de
                        // SkillRegistry la validera à ce moment-là.
                    } else {
                        val candidate = target
                            .replace("{{input}}", "placeholder")
                            .replace("{{prev}}", "placeholder")
                        if (candidate.startsWith("http")) {
                            val check = ssrfValidator.validate(candidate)
                            if (!check.ok) errors += "Étape $idx ($type) : ${check.reason}"
                        } else {
                            errors += "Étape $idx ($type) : URL non absolue ($target)"
                        }
                    }
                }
                "GITHUB_API" -> {
                    if (step.target.trim().startsWith("http")) {
                        errors += "Étape $idx (GITHUB_API) : endpoint relatif requis, pas d'URL absolue"
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Synchronisation disque -> staging (ne plus activer automatiquement)
    // ------------------------------------------------------------------

    /**
     * Rechargement à chaud depuis `Download/LayaOmni/Skills/<dossier>/` :
     * un nouveau dossier est DÉPLACÉ en staging (DRAFT), jamais activé.
     * Retourne le nombre de dossiers traités (mis en staging ou
     * "grand-père" avec manifeste APPROVED).
     */
    suspend fun syncSkillsFromDisk(): Int = withContext(Dispatchers.IO) {
        if (!storageGuard.isStorageReady) return@withContext 0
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

            val existing = skillDao.getById(cleanId)
            val prodManifest = staging.readProductionManifest(cleanId)
            if (existing != null) {
                // Compétence déjà en production : on lui donne un manifeste
                // APPROVED (grand-père pré-Étape 3) si elle n'en a pas.
                if (prodManifest == null) {
                    val mode = Regex("""MODE\s+D[ÉE]TECT[ÉE]\s*:\s*([A-Z_]+)""", RegexOption.IGNORE_CASE)
                        .find(mdText)?.groupValues?.getOrNull(1)?.uppercase() ?: "SKILL_ONLY"
                    staging.writeLegacyApprovedManifest(
                        id = cleanId, name = existing.name, domain = existing.domain,
                        description = existing.description, kind = skillKindForMode(mode)
                    )
                    synced++
                }
                return@forEach
            }
            if (staging.readStagedManifest(cleanId) != null) return@forEach

            val lines = mdText.lines()
            val detectedMode = Regex("""MODE\s+D[ÉE]TECT[ÉE]\s*:\s*([A-Z_]+)""", RegexOption.IGNORE_CASE)
                .find(mdText)?.groupValues?.getOrNull(1)?.uppercase() ?: if (mcpFile.exists()) "MCP_ONLY" else "SKILL_ONLY"
            val title = lines.firstOrNull { it.trimStart().startsWith("# ") }
                ?.removePrefix("#")?.trim()?.takeIf { it.isNotBlank() } ?: cleanId
            val domain = Regex("""^(?:Domain|Domaine|Cat[ée]gorie)\s*:\s*(.+)$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
                .find(mdText)?.groupValues?.getOrNull(1)?.trim()
                ?: if (detectedMode == "MCP_ONLY") "Connecteurs & MCP" else "Personnalisé"
            val descLine = lines.firstOrNull { ln ->
                val t = ln.trim()
                t.isNotBlank() && !t.startsWith("#") && !t.startsWith("MODE ") &&
                    !Regex("""^(Domain|Domaine|Keywords|Mots-cl[ée]s|Default|DefaultArg)\s*:""", RegexOption.IGNORE_CASE).containsMatchIn(t)
            }.orEmpty().take(180)

            val parsedSpec = if (mcpText.isNotBlank()) {
                runCatching { json.decodeFromString<DynamicWorkflowSpec>(mcpText) }.getOrNull()
                    ?.takeIf { it.steps.isNotEmpty() }
            } else null
            val now = System.currentTimeMillis()
            val manifest = SkillManifest(
                id = cleanId, name = title, domain = domain,
                description = "MODE DÉTECTÉ : $detectedMode — $descLine",
                kind = skillKindForMode(detectedMode), status = SkillStatus.DRAFT,
                version = 1, provenance = "disk-drop:${dir.name}",
                createdAt = now, updatedAt = now
            )
            val validation = validateStagedSkill(manifest, parsedSpec, mdText)
            val finalManifest = if (validation.ok) manifest.copy(status = SkillStatus.STAGED)
            else manifest.copy(status = SkillStatus.VALIDATION_FAILED, validationErrors = validation.errors)
            if (staging.writeStaged(finalManifest, mdText, mcpText.ifBlank { null })) {
                // Le dossier déposé est déplacé : seule la staging le
                // détient désormais, jusqu'à approbation explicite.
                // (On supprime le dossier d'origine, dont le nom peut
                // différer de l'id normalisé.)
                dir.deleteRecursively()
                synced++
            }
        }
        synced
    }

    suspend fun createSkillFromIntent(userDescription: String): Result<SkillEntity> = withContext(Dispatchers.IO) {
        if (!storageGuard.isStorageReady) {
            return@withContext Result.failure(
                IllegalStateException("Stockage non prêt : accorde l'accès à Download/LayaOmni avant de créer un outil.")
            )
        }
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

        val mdHeader = "MODE DÉTECTÉ : $cleanMode"
        val mdBody = parsed.skillMarkdown.ifBlank {
            "$mdHeader\n\n# ${parsed.name}\nDomaine: ${parsed.domain}\nMots-clés: ${parsed.keywords.joinToString(", ")}\n\n${parsed.description}\n\n## Étapes\n" +
                parsed.steps.joinToString("\n") { "- **${it.type}** : ${it.target} ${it.promptTemplate}".trim() }
        }.let { if (it.startsWith("MODE DÉTECTÉ")) it else "$mdHeader\n\n$it" }

        val wfSpec = DynamicWorkflowSpec(cleanMode, parsed.steps)
        val mcpJson = if (cleanMode == "MCP_ONLY" || cleanMode == "SKILL_AND_MCP") json.encodeToString(wfSpec) else null
        val now = System.currentTimeMillis()
        val prevVersion = staging.readStagedManifest(cleanId)?.version ?: 0
        val manifest = SkillManifest(
            id = cleanId,
            name = parsed.name.ifBlank { cleanId },
            domain = parsed.domain.ifBlank { if (cleanMode == "MCP_ONLY") "Connecteurs & MCP" else "Personnalisé" },
            description = "$mdHeader — ${parsed.description}",
            kind = skillKindForMode(cleanMode),
            status = SkillStatus.DRAFT,
            version = prevVersion + 1,
            provenance = "generated:intent",
            createdAt = staging.readStagedManifest(cleanId)?.createdAt ?: now,
            updatedAt = now
        )
        val validation = validateStagedSkill(manifest, wfSpec, mdBody)
        if (!validation.ok) {
            staging.writeStaged(
                manifest.copy(status = SkillStatus.VALIDATION_FAILED, validationErrors = validation.errors),
                mdBody, mcpJson
            )
            return@withContext Result.failure(
                IllegalStateException("Validation échouée : ${validation.errors.joinToString("; ")}")
            )
        }
        if (!staging.writeStaged(manifest.copy(status = SkillStatus.STAGED), mdBody, mcpJson)) {
            return@withContext Result.failure(IllegalStateException("Écriture en staging impossible (stockage non prêt ?)."))
        }
        // Entité EN STAGING : pas d'upsert Room, pas d'activation.
        Result.success(
            SkillEntity(
                id = cleanId,
                name = "${parsed.name.ifBlank { cleanId }} [$cleanMode]",
                domain = parsed.domain.ifBlank { if (cleanMode == "MCP_ONLY") "Connecteurs & MCP" else "Personnalisé" },
                description = "$mdHeader — ${parsed.description}",
                keywords = parsed.keywords.joinToString("|") { it.trim().lowercase() },
                isNative = false,
                isDynamic = true,
                workflowJson = mcpJson ?: json.encodeToString(wfSpec)
            )
        )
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
  "stageSummary": "Synthèse de ce que tu as compris et du palier actuel (Macro ou Micro)",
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
        // La cible peut être en staging ou en production ; la modification
        // crée TOUJOURS une nouvelle version en staging, jamais en production.
        val stagedTargets = staging.listStaged()
        val stagedTarget = stagedTargets.firstOrNull {
            it.manifest.id.equals(skillIdOrName.trim(), true) ||
                it.manifest.name.contains(skillIdOrName.trim(), true) ||
                skillIdOrName.contains(it.manifest.id, true)
        }
        val roomTarget = if (stagedTarget == null) {
            skillDao.getAllSnapshot().filter { it.isDynamic }.firstOrNull {
                it.id.equals(skillIdOrName.trim(), true) || it.name.contains(skillIdOrName.trim(), true) || skillIdOrName.contains(it.id, true)
            } ?: skillDao.getAllSnapshot().filter { it.isDynamic }.maxByOrNull { it.usageCount }
        } else null
        if (stagedTarget == null && roomTarget == null) {
            return@withContext Result.failure(IllegalStateException("Aucun outil dynamique trouvé à modifier."))
        }
        val curMd = if (stagedTarget != null) stagedTarget.skillMarkdown else {
            val curDir = File(storageGuard.skillsDir, roomTarget!!.id)
            File(curDir, "SKILL.md").takeIf { it.exists() }?.readText(Charsets.UTF_8).orEmpty()
        }
        val curWorkflow = if (stagedTarget != null) (stagedTarget.mcpJson.orEmpty()) else (roomTarget!!.workflowJson.orEmpty())
        val targetId = stagedTarget?.manifest?.id ?: roomTarget!!.id
        val targetName = stagedTarget?.manifest?.name ?: roomTarget!!.name
        val editReq = "Modifie l'outil existant '$targetName' (id: $targetId).\nSKILL.md ACTUEL:\n$curMd\nWORKFLOW ACTUEL:\n$curWorkflow\nMODIFICATION DEMANDÉE:\n$userFeedback"
        createSkillFromIntent(editReq)
    }
}

class SkillRegistry(
    private val skillDao: SkillDao,
    private val aiRouter: UnifiedAiRouter,
    nativeList: List<NativeSkill>,
    private val storageGuard: StorageGuard? = null,
    private val ssrfValidator: SsrfUrlValidator = SsrfUrlValidator(null)
) {
    private val nativeMap = nativeList.associateBy { it.id }
    private val json = Json { ignoreUnknownKeys = true }
    private val stagingStore: SkillStagingStore? = storageGuard?.let { SkillStagingStore(it) }

    /**
     * Étape 3 — Verrou d'approbation. Une compétence dynamique n'est
     * exécutable que si :
     * - elle est native (code livré, pas un workflow dynamique), ou
     * - elle n'a pas de workflow (prompt-only, exécution LLM sans effet
     *   externe direct), ou
     * - son manifeste de production est APPROVED, ou
     * - c'est un connecteur livré avec l'application (catalogue).
     * Sinon : refus explicite, avec renvoi vers l'écran d'approbation.
     */
    private fun isApprovedForExecution(entity: SkillEntity): Boolean {
        if (entity.isNative) return true
        if (!entity.isDynamic) return true
        if (entity.workflowJson.isNullOrBlank()) return true
        if (entity.id in SkillCatalogSeeder.BUILTIN_DYNAMIC_IDS) return true
        val manifest = stagingStore?.readProductionManifest(entity.id)
        // Aucun manifeste = compétence héritée pré-Étape 3 (la factory ne
        // crée plus d'entité Room sans manifeste) : elle reçoit son
        // manifeste APPROVED au prochain syncSkillsFromDisk().
        if (manifest == null) return true
        return manifest.status == SkillStatus.APPROVED
    }

    suspend fun executeSkillById(skillId: String, input: String, ctx: SkillContext): SkillResult {
        val entity = skillDao.getById(skillId) ?: return SkillResult.Error("Skill '$skillId' introuvable.")
        if (!isApprovedForExecution(entity)) {
            return SkillResult.Error(
                "Skill '${entity.name}' en attente d'approbation : il est en staging " +
                    "dans Sandbox/Staging/${entity.id}/. Approuve-le dans l'écran Assistant avant de l'exécuter."
            )
        }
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

    /** Client HTTP sans suivi automatique des redirections : chaque Location est re-validée. */
    private fun noRedirectClient(ctx: SkillContext): okhttp3.OkHttpClient =
        ctx.http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    private fun executeGetWithRedirects(
        client: okhttp3.OkHttpClient, url: String, userAgent: String
    ): Result<String> = runCatching {
        var current = url
        repeat(5) { hop ->
            val resp = client.newCall(
                Request.Builder().url(current).header("User-Agent", userAgent).build()
            ).execute()
            resp.use {
                if (it.isRedirect) {
                    val loc = it.header("Location")
                        ?: error("Redirection sans Location")
                    val check = ssrfValidator.validateRedirect(current, loc)
                    if (!check.ok) error("Redirection bloquée : ${check.reason}")
                    current = java.net.URI(current).resolve(loc).toString()
                    return@repeat
                }
                if (!it.isSuccessful) error("HTTP ${it.code}")
                return Result.success(it.body?.string().orEmpty())
            }
        }
        error("Trop de redirections")
    }

    private suspend fun executeDynamicWorkflow(entity: SkillEntity, input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val spec = runCatching { json.decodeFromString<DynamicWorkflowSpec>(entity.workflowJson!!) }
            .getOrElse { return@withContext SkillResult.Error("Workflow invalide.") }
        var prev = input
        var lastModel: String? = null
        val modeBanner = if (spec.mode.isNotBlank()) "MODE DÉTECTÉ : ${spec.mode}\n\n" else ""
        val httpNoRedirect = noRedirectClient(ctx)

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
                    val check = ssrfValidator.validate(url)
                    if (!check.ok) return@withContext SkillResult.Error("HTTP_GET bloqué (anti-SSRF) : ${check.reason}")
                    prev = executeGetWithRedirects(httpNoRedirect, url, "LayaOmni-Connector/1.0").fold(
                        onSuccess = { raw ->
                            if (raw.trimStart().startsWith("<")) Jsoup.parse(raw).text().take(10_000) else raw.take(10_000)
                        },
                        onFailure = { return@withContext SkillResult.Error("HTTP_GET : ${it.message}") }
                    )
                }
                "HTTP_POST_JSON" -> {
                    val url = step.target.replace("{{input}}", input.trim())
                    val check = ssrfValidator.validate(url)
                    if (!check.ok) return@withContext SkillResult.Error("HTTP_POST_JSON bloqué (anti-SSRF) : ${check.reason}")
                    val bodyStr = step.bodyTemplate.ifBlank { """{"query":{{input}}}""" }
                        .replace("{{input}}", JsonPrimitive(input).toString())
                        .replace("{{prev}}", JsonPrimitive(prev.take(4000)).toString())
                    prev = runCatching {
                        httpNoRedirect.newCall(
                            Request.Builder().url(url)
                                .header("User-Agent", "LayaOmni-Connector/1.0")
                                .post(bodyStr.toRequestBody("application/json".toMediaType()))
                                .build()
                        ).execute().use {
                            if (it.isRedirect) error("Redirection non suivie pour HTTP_POST_JSON")
                            if (!it.isSuccessful) error("HTTP ${it.code}")
                            it.body?.string().orEmpty().take(10_000)
                        }
                    }.getOrElse { return@withContext SkillResult.Error("HTTP_POST_JSON : ${it.message}") }
                }
                "RSS_FEED" -> {
                    val feedUrl = input.trim().takeIf { it.startsWith("http") } ?: step.target
                    val check = ssrfValidator.validate(feedUrl)
                    if (!check.ok) return@withContext SkillResult.Error("RSS_FEED bloqué (anti-SSRF) : ${check.reason}")
                    prev = runCatching {
                        val xml = executeGetWithRedirects(httpNoRedirect, feedUrl, "LayaOmni-RSS/1.0").getOrThrow()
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
                            // Plus de chemin en dur : le chemin vient des paramètres.
                            val dbPath = ctx.vault?.getMedicalDbPath().orEmpty()
                            if (dbPath.isBlank()) "Chemin medical_fts.db non configuré (paramètres)."
                            else ctx.offlineReader?.searchDatabase(dbPath, q, 4)?.getOrElse { "Erreur SQLite : ${it.message}" } ?: "Lecteur indisponible."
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
