package com.bennoura.laya.skills.core

import com.bennoura.laya.core.ai.UnifiedAiRouter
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
    val appGenerator: CareerApplicationGenerator
)

interface NativeSkill {
    val id: String
    suspend fun execute(input: String, ctx: SkillContext): SkillResult
}

@Serializable data class DynamicWorkflowStep(val type: String, val target: String = "", val promptTemplate: String = "")
@Serializable data class DynamicWorkflowSpec(val steps: List<DynamicWorkflowStep> = emptyList())
