package com.bennoura.laya.skills.core

import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.CognitiveMemoryVault
import com.bennoura.laya.core.db.OfflineVaultReader
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.StorageGuard
import com.bennoura.laya.skills.career.CareerApplicationGenerator
import com.bennoura.laya.skills.career.JobRadarEngine
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient

sealed interface SkillResult {
    data class Markdown(val title: String, val content: String, val modelUsed: String? = null) : SkillResult
    data class Files(val title: String, val message: String, val paths: List<String>) : SkillResult
    data class Error(val message: String) : SkillResult
}

data class SkillContext(
    val aiRouter: UnifiedAiRouter,
    val http: OkHttpClient,
    val storageGuard: StorageGuard,
    val jobRadar: JobRadarEngine,
    val appGenerator: CareerApplicationGenerator,
    val vault: SecretVault? = null,
    val memoryVault: CognitiveMemoryVault? = null,
    val offlineReader: OfflineVaultReader? = null
)

interface NativeSkill {
    val id: String
    suspend fun execute(input: String, ctx: SkillContext): SkillResult
}

/**
 * Étape 3 — Types d'étapes exécutables par un workflow dynamique.
 * Cette liste est la définition canonique : elle correspond exactement aux
 * branches implémentées dans `SkillRegistry.executeDynamicWorkflow`.
 * Tout autre type est rejeté à la validation, avant toute approbation.
 */
val ALLOWED_WORKFLOW_STEP_TYPES: Set<String> = setOf(
    "HTTP_GET", "HTTP_POST_JSON", "RSS_FEED", "GITHUB_API", "WEB_SEARCH",
    "SQLITE_READ", "MEMORY_WRITE", "CALL_NATIVE", "LLM_TRANSFORM"
)

@Serializable
data class DynamicWorkflowStep(
    val type: String,
    val target: String = "",
    val promptTemplate: String = "",
    val bodyTemplate: String = ""
)

@Serializable
data class DynamicWorkflowSpec(
    val mode: String = "SKILL_ONLY",
    val steps: List<DynamicWorkflowStep> = emptyList()
)
