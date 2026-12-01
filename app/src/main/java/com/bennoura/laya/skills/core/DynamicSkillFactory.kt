package com.bennoura.laya.skills.core

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.SkillDao
import com.bennoura.laya.core.db.SkillEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder

@Serializable
private data class SynthesizedSkillPayload(
    val id: String, val name: String, val domain: String, val description: String,
    val keywords: List<String>, val steps: List<DynamicWorkflowStep>
)

class DynamicSkillFactory(private val aiRouter: UnifiedAiRouter, private val skillDao: SkillDao) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun createSkillFromIntent(userDescription: String): Result<SkillEntity> {
        val prompt = """Tu es la Skill Factory de LayaOmni. Crée un nouvel outil modulable pour : "$userDescription".
Types d'étapes : "HTTP_GET" (target = URL avec {{input}}), "CALL_NATIVE" (target = web_scrape|ping_diag|weather_now|job_radar|imap_sync|medical_fts_lookup|obsidian_vault_search|storage_cleaner), "LLM_TRANSFORM" (promptTemplate avec {{input}} et {{prev}}).
JSON strict : {"id":"snake_case","name":"Nom court","domain":"Catégorie","description":"1 phrase","keywords":["mot1","mot2"],"steps":[{"type":"LLM_TRANSFORM","target":"","promptTemplate":"..."}]}"""

        val resp = aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.2).getOrElse { return Result.failure(it) }
        val parsed = runCatching { json.decodeFromString<SynthesizedSkillPayload>(resp.text) }
            .getOrElse { return Result.failure(IllegalStateException("Échec parsing Skill Factory : ${it.message}")) }
        val cleanId = parsed.id.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_').ifBlank { "custom_${System.currentTimeMillis() / 1000}" }
        val entity = SkillEntity(cleanId, parsed.name.ifBlank { cleanId }, parsed.domain.ifBlank { "Personnalisé" }, parsed.description, parsed.keywords.joinToString("|") { it.trim().lowercase() }, isNative = false, isDynamic = true, workflowJson = json.encodeToString(DynamicWorkflowSpec(parsed.steps)))
        skillDao.upsert(entity)
        return Result.success(entity)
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
        val tokens = query.lowercase().replace(Regex("[^a-z0-9à-ÿ]+"), " ").trim().split(Regex("\\s+")).filter { it.length >= 3 }.take(6)
        val candidates = if (tokens.isNotEmpty()) {
            skillDao.getAllSnapshot().map { sk ->
                val hay = "${sk.id} ${sk.name} ${sk.domain} ${sk.description} ${sk.keywords}".lowercase()
                sk to tokens.count { it in hay }
            }.filter { it.second > 0 }.sortedByDescending { it.second }.take(15).map { it.first }
        } else emptyList()
        if (candidates.isNotEmpty()) {
            val listTxt = candidates.joinToString("\n") { "- ${it.id} | ${it.name} | ${it.description}" }
            val routed = aiRouter.generate("Choisis si l'un de ces outils correspond exactement, sinon NONE.\n$listTxt\nDemande: \"$query\"\nJSON strict: {\"tool_id\":\"id_ou_NONE\",\"arg\":\"...\"}", mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0).getOrNull()
            val obj = routed?.let { runCatching { Json.parseToJsonElement(it.text) }.getOrNull() as? JsonObject }
            val tid = obj?.get("tool_id")?.jsonPrimitive?.contentOrNull.orEmpty()
            val arg = obj?.get("arg")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { query }
            if (tid.isNotBlank() && tid != "NONE" && skillDao.getById(tid) != null) return executeSkillById(tid, arg, ctx)
        }
        return aiRouter.generate(query, mode = AiMode.FAST_ECONOMY)
            .fold(onSuccess = { SkillResult.Markdown("Assistant Laya", it.text, it.modelUsed) }, onFailure = { SkillResult.Error(it.message ?: "Erreur IA") })
    }

    private suspend fun executeDynamicWorkflow(entity: SkillEntity, input: String, ctx: SkillContext): SkillResult {
        val spec = runCatching { json.decodeFromString<DynamicWorkflowSpec>(entity.workflowJson!!) }.getOrElse { return SkillResult.Error("Workflow invalide.") }
        var prev = input; var lastModel: String? = null
        for (step in spec.steps) {
            when (step.type) {
                "CALL_NATIVE" -> when (val res = nativeMap[step.target]?.execute(prev, ctx)) {
                    is SkillResult.Markdown -> { prev = res.content; lastModel = res.modelUsed }
                    is SkillResult.Files -> prev = "${res.message}\n${res.paths.joinToString("\n")}"
                    is SkillResult.Error -> return res
                    null -> return SkillResult.Error("Primitive inconnue: ${step.target}")
                }
                "HTTP_GET" -> {
                    val url = step.target.replace("{{input}}", URLEncoder.encode(input, "UTF-8"))
                    prev = runCatching {
                        ctx.http.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()).execute().use {
                            if (!it.isSuccessful) error("HTTP ${it.code}")
                            val raw = it.body?.string().orEmpty()
                            if (raw.trimStart().startsWith("<")) Jsoup.parse(raw).text().take(8000) else raw.take(8000)
                        }
                    }.getOrElse { return SkillResult.Error("HTTP_GET : ${it.message}") }
                }
                "LLM_TRANSFORM" -> {
                    val r = aiRouter.generate(step.promptTemplate.replace("{{input}}", input).replace("{{prev}}", prev.take(14_000)), mode = AiMode.FAST_ECONOMY)
                        .getOrElse { return SkillResult.Error("LLM : ${it.message}") }
                    prev = r.text; lastModel = r.modelUsed
                }
            }
        }
        return SkillResult.Markdown(entity.name, prev, lastModel)
    }
}
