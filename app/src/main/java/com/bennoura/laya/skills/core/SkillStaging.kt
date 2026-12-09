package com.bennoura.laya.skills.core

import com.bennoura.laya.core.storage.StorageGuard
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * ÉTAPE 3, OPTION A — Staging des compétences dynamiques.
 *
 * Une compétence générée ou déposée ne vit JAMAIS directement en production.
 * Elle est écrite dans `Sandbox/Staging/<id>/` avec un manifeste JSON
 * (`manifest.json`) qui porte son statut, sa version, sa provenance et son
 * type. Seule l'approbation explicite déplace le dossier vers
 * `Skills/<id>/` (production) et l'inscrit en Room.
 *
 * Le statut n'est PAS une colonne Room (décision Option A, validée par
 * l'utilisateur) : il vit dans le manifeste, ce qui garde les compétences
 * portables (un dossier + son manifeste suffisent) et regroupe toutes les
 * migrations Room dans l'Étape 4.
 */
enum class SkillKind { NATIVE, WORKFLOW, CONNECTOR, PROMPT_ONLY }

enum class SkillStatus { DRAFT, STAGED, VALIDATION_FAILED, APPROVED, REJECTED, QUARANTINED }

/** Type d'une compétence à partir du mode de génération (SKILL_ONLY / MCP_ONLY / SKILL_AND_MCP). */
fun skillKindForMode(mode: String): SkillKind = when (mode.uppercase().trim()) {
    "MCP_ONLY" -> SkillKind.CONNECTOR
    "SKILL_AND_MCP" -> SkillKind.WORKFLOW
    else -> SkillKind.PROMPT_ONLY
}

/**
 * Verrou d'approbation — RÈGLE UNIQUE, partagée par le registre
 * d'exécution (`SkillRegistry`) et par la décision sémantique
 * (Gemma Decision / Gemini Decision) : une compétence est exécutable
 * (et donc routable) si elle est native, non dynamique, prompt-only
 * (sans workflow), un connecteur livré, ou si son manifeste de
 * production est APPROVED. Sans manifeste, c'est une compétence
 * héritée pré-Étape 3, routable en attendant son manifeste.
 */
fun isSkillApprovedForExecution(
    entity: com.bennoura.laya.core.db.SkillEntity,
    stagingStore: SkillStagingStore?
): Boolean {
    if (entity.isNative) return true
    if (!entity.isDynamic) return true
    if (entity.workflowJson.isNullOrBlank()) return true
    if (entity.id in SkillCatalogSeeder.BUILTIN_DYNAMIC_IDS) return true
    val manifest = stagingStore?.readProductionManifest(entity.id)
    if (manifest == null) return true
    return manifest.status == SkillStatus.APPROVED
}

data class SkillManifest(
    val id: String,
    val name: String,
    val domain: String,
    val description: String,
    val kind: SkillKind,
    val status: SkillStatus,
    val version: Int,
    val provenance: String,
    val createdAt: Long,
    val updatedAt: Long,
    val validationErrors: List<String> = emptyList(),
    val source: String = "dynamic-factory"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("domain", domain)
        put("description", description)
        put("kind", kind.name)
        put("status", status.name)
        put("version", version)
        put("provenance", provenance)
        put("createdAt", createdAt)
        put("updatedAt", updatedAt)
        put("validationErrors", JSONArray(validationErrors))
        put("source", source)
    }

    companion object {
        fun fromJson(obj: JSONObject): SkillManifest? = runCatching {
            val kind = runCatching { SkillKind.valueOf(obj.optString("kind", "PROMPT_ONLY")) }
                .getOrDefault(SkillKind.PROMPT_ONLY)
            val status = runCatching { SkillStatus.valueOf(obj.optString("status", "DRAFT")) }
                .getOrDefault(SkillStatus.DRAFT)
            val errors = obj.optJSONArray("validationErrors")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optString(i, "").takeIf { it.isNotBlank() } }
            }.orEmpty()
            SkillManifest(
                id = obj.optString("id", ""),
                name = obj.optString("name", ""),
                domain = obj.optString("domain", ""),
                description = obj.optString("description", ""),
                kind = kind,
                status = status,
                version = obj.optInt("version", 1),
                provenance = obj.optString("provenance", ""),
                createdAt = obj.optLong("createdAt", 0L),
                updatedAt = obj.optLong("updatedAt", 0L),
                validationErrors = errors,
                source = obj.optString("source", "dynamic-factory")
            ).takeIf { it.id.isNotBlank() }
        }.getOrNull()
    }
}

/** Une compétence en staging, avec ses fichiers, prête à être examinée. */
data class StagedSkill(
    val manifest: SkillManifest,
    val skillMarkdown: String,
    val mcpJson: String?
)

class SkillStagingStore(private val storageGuard: StorageGuard) {

    fun stagingDirFor(id: String): File = File(storageGuard.stagingDir, id)
    fun productionDirFor(id: String): File = File(storageGuard.skillsDir, id)
    private fun manifestFile(dir: File): File = File(dir, "manifest.json")

    fun readManifest(dir: File): SkillManifest? {
        val f = manifestFile(dir)
        if (!f.exists()) return null
        return runCatching { SkillManifest.fromJson(JSONObject(f.readText(Charsets.UTF_8))) }.getOrNull()
    }

    fun readStagedManifest(id: String): SkillManifest? = readManifest(stagingDirFor(id))
    fun readProductionManifest(id: String): SkillManifest? = readManifest(productionDirFor(id))

    fun writeManifest(dir: File, manifest: SkillManifest): Boolean {
        if (!storageGuard.isStorageReady) return false
        return runCatching {
            dir.mkdirs()
            manifestFile(dir).writeText(manifest.toJson().toString(2), Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    /** Écrit (ou réécrit) une compétence en staging, avec son manifeste. */
    fun writeStaged(manifest: SkillManifest, skillMarkdown: String, mcpJson: String?): Boolean {
        if (!storageGuard.isStorageReady) return false
        return runCatching {
            val dir = stagingDirFor(manifest.id).apply { mkdirs() }
            File(dir, "SKILL.md").writeText(skillMarkdown, Charsets.UTF_8)
            if (mcpJson != null) File(dir, "mcp_connector.json").writeText(mcpJson, Charsets.UTF_8)
            else File(dir, "mcp_connector.json").takeIf { it.exists() }?.delete()
            writeManifest(dir, manifest)
        }.getOrDefault(false)
    }

    fun readStaged(id: String): StagedSkill? {
        val dir = stagingDirFor(id)
        val manifest = readManifest(dir) ?: return null
        val md = File(dir, "SKILL.md").takeIf { it.exists() }?.readText(Charsets.UTF_8).orEmpty()
        val mcp = File(dir, "mcp_connector.json").takeIf { it.exists() }?.readText(Charsets.UTF_8)
        return StagedSkill(manifest, md, mcp)
    }

    fun listStaged(): List<StagedSkill> {
        val root = storageGuard.stagingDir
        if (!root.exists()) return emptyList()
        return root.listFiles()?.filter { it.isDirectory }
            ?.mapNotNull { dir -> readStaged(dir.name) }
            ?.sortedByDescending { it.manifest.updatedAt }
            .orEmpty()
    }

    /**
     * Approbation : déplace le staging vers la production et y inscrit le
     * manifeste avec le statut APPROVED. Le dossier de staging disparaît.
     */
    fun moveStagedToProduction(id: String, approvedManifest: SkillManifest): Boolean {
        if (!storageGuard.isStorageReady) return false
        return runCatching {
            val staged = stagingDirFor(id)
            val prod = productionDirFor(id).apply { mkdirs() }
            staged.listFiles()?.forEach { src ->
                if (src.isFile) src.copyTo(File(prod, src.name), overwrite = true)
            }
            writeManifest(prod, approvedManifest.copy(status = SkillStatus.APPROVED, updatedAt = System.currentTimeMillis()))
            staged.deleteRecursively()
            true
        }.getOrDefault(false)
    }

    fun deleteStaged(id: String): Boolean =
        runCatching { stagingDirFor(id).deleteRecursively() }.getOrDefault(false)

    fun deleteProduction(id: String): Boolean =
        runCatching { productionDirFor(id).deleteRecursively() }.getOrDefault(false)

    /** Manifeste APPROVED pour une compétence héritée (pré-Étape 3), sans staging. */
    fun writeLegacyApprovedManifest(
        id: String, name: String, domain: String, description: String, kind: SkillKind
    ): Boolean {
        val now = System.currentTimeMillis()
        return writeManifest(
            productionDirFor(id),
            SkillManifest(
                id = id, name = name, domain = domain, description = description,
                kind = kind, status = SkillStatus.APPROVED, version = 1,
                provenance = "legacy-pre-step3", createdAt = now, updatedAt = now
            )
        )
    }
}
