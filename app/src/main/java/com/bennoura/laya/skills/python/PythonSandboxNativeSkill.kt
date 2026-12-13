package com.bennoura.laya.skills.python

import android.content.Context
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PythonSandboxNativeSkill(context: Context) : NativeSkill {
    override val id: String = "python_sandbox"
    private val client = PythonSandboxClient(context)

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val source = input.trim()
            .removePrefix("```python")
            .removePrefix("```py")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (source.isBlank()) {
            return@withContext SkillResult.Markdown(
                "Python local (CPython)",
                "Envoie un script Python. CPython et NumPy sont exécutés localement, sans appel au modèle."
            )
        }
        runCatching { client.execute(source) }
            .fold(
                onSuccess = { output ->
                    SkillResult.Markdown("Résultat Python local", "```text\n${output.ifBlank { "(aucune sortie)" }}\n```", "CPython Chaquopy")
                },
                onFailure = { error -> SkillResult.Error(error.message ?: "Échec de l'exécution Python.") }
            )
    }
}
