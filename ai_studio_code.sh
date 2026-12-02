python3 - << 'PY'
# 1. OfflineVaultReader.kt : filtre colonne { Nom } FTS5 + ligatures oe <-> œ
p1 = "app/src/main/java/com/bennoura/laya/core/db/OfflineVaultReader.kt"
t1 = open(p1, encoding="utf-8").read()

old_search = '''                val ftsAnd = tokens.joinToString(" AND ") { "$it*" }
                val ftsOr = tokens.joinToString(" OR ") { "$it*" }
                val out = linkedMapOf<Long, MedicalRecord>()

                val sqlExactPatho = """
                    SELECT rowid AS _rid, * FROM "$table"
                    WHERE "$table" MATCH ? AND $pathologyFilterSql AND LOWER(COALESCE("Nom",'')) LIKE ?
                    ORDER BY CASE WHEN LOWER("Nom") = ? THEN 0 WHEN LOWER("Nom") LIKE ? THEN 1 ELSE 2 END,
                             CASE WHEN COALESCE("Symptome",'') != '' THEN 0 ELSE 1 END,
                             LENGTH("Nom") ASC, bm25("$table") ASC
                    LIMIT ?
                """.trimIndent()
                runCatching {
                    conn.prepare(sqlExactPatho).use { st ->
                        st.bindText(1, ftsAnd); st.bindText(2, "%$cleanQ%"); st.bindText(3, cleanQ); st.bindText(4, "$cleanQ%"); st.bindLong(5, limit.toLong())
                        collectRecords(st, out)
                    }
                }

                if (out.size < limit) {
                    val sqlPatho = """
                        SELECT rowid AS _rid, * FROM "$table"
                        WHERE "$table" MATCH ? AND $pathologyFilterSql
                        ORDER BY CASE WHEN LOWER(COALESCE("Nom",'')) LIKE ? THEN 0 ELSE 1 END,
                                 CASE WHEN COALESCE("Symptome",'') != '' THEN 0 ELSE 1 END,
                                 bm25("$table") ASC
                        LIMIT ?
                    """.trimIndent()
                    for (expr in listOf(ftsAnd, ftsOr)) {
                        if (out.size >= limit) break
                        runCatching {
                            conn.prepare(sqlPatho).use { st ->
                                st.bindText(1, expr); st.bindText(2, "%$cleanQ%"); st.bindLong(3, limit.toLong())
                                collectRecords(st, out)
                            }
                        }
                    }
                }'''

new_search = '''                val ftsAnd = tokens.joinToString(" AND ") { toFtsTerm(it) }
                val ftsOr = tokens.joinToString(" OR ") { toFtsTerm(it) }
                val nomAnd = "{ Nom } : ($ftsAnd)"
                val nomOr = "{ Nom } : ($ftsOr)"
                val out = linkedMapOf<Long, MedicalRecord>()

                val sqlNomPriority = """
                    SELECT rowid AS _rid, * FROM "$table"
                    WHERE "$table" MATCH ? AND $pathologyFilterSql
                    ORDER BY CASE WHEN LOWER(COALESCE("Nom",'')) = ? THEN 0 WHEN LOWER(COALESCE("Nom",'')) LIKE ? THEN 1 ELSE 2 END,
                             CASE WHEN COALESCE("Symptome",'') != '' THEN 0 ELSE 1 END,
                             LENGTH("Nom") ASC, bm25("$table") ASC
                    LIMIT ?
                """.trimIndent()

                for (expr in listOf(nomAnd, ftsAnd, nomOr, ftsOr)) {
                    if (out.size >= limit) break
                    runCatching {
                        conn.prepare(sqlNomPriority).use { st ->
                            st.bindText(1, expr); st.bindText(2, cleanQ); st.bindText(3, "$cleanQ%"); st.bindLong(4, limit.toLong())
                            collectRecords(st, out)
                        }
                    }
                }'''

assert old_search in t1, "Anchor old_search introuvable"
t1 = t1.replace(old_search, new_search, 1)

helper_anchor = "    fun tokenizeFts("
helper_code = '''    private fun toFtsTerm(tok: String): String = when {
        "oe" in tok -> "($tok* OR ${tok.replace("oe", "œ")}*)"
        "œ" in tok -> "($tok* OR ${tok.replace("œ", "oe")}*)"
        else -> "$tok*"
    }

    fun tokenizeFts('''
assert helper_anchor in t1
t1 = t1.replace(helper_anchor, helper_code, 1)
t1 = t1.replace('val colAnd = "{ $clinicalCols } : (${tokens.joinToString(" AND ") { "$it*" }})"', 'val colAnd = "{ $clinicalCols } : (${tokens.joinToString(" AND ") { toFtsTerm(it) }})"')
t1 = t1.replace('val colOr = "{ $clinicalCols } : (${tokens.joinToString(" OR ") { "$it*" }})"', 'val colOr = "{ $clinicalCols } : (${tokens.joinToString(" OR ") { toFtsTerm(it) }})"')
t1 = t1.replace('val broadAnd = tokens.joinToString(" AND ") { "$it*" }', 'val broadAnd = tokens.joinToString(" AND ") { toFtsTerm(it) }')
t1 = t1.replace('val broadOr = tokens.joinToString(" OR ") { "$it*" }', 'val broadOr = tokens.joinToString(" OR ") { toFtsTerm(it) }')
open(p1, "w", encoding="utf-8").write(t1)
print("OfflineVaultReader.kt OK")

# 2. BuiltInNativeSkills.kt : Elephant-Goldfish rapide sans collision 429
p2 = "app/src/main/java/com/bennoura/laya/skills/nativeimpl/BuiltInNativeSkills.kt"
t2 = open(p2, encoding="utf-8").read()
s_idx = t2.index("class ElephantGoldfishNativeSkill : NativeSkill {")
e_idx = t2.index("class WebScrapeNativeSkill : NativeSkill {")
new_egm = '''class ElephantGoldfishNativeSkill : NativeSkill {
    override val id = "elephant_goldfish"
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        if (input.isBlank()) {
            return SkillResult.Markdown(
                "Elephant-Goldfish Model (EGM)",
                "Décris ton projet, architecture ou problème à spécifier.\\n\\n**Comment fonctionne EGM :**\\n1. **Phase Éléphant** : rédige la Spécification Technique / RFC complète.\\n2. **Phase Goldfish (Mémoire Zéro)** : panel indépendant *stateless* (sans aucun historique) qui audite la spec à froid sous 3 angles (Compréhension, Edge Cases, Sécurité/Hypothèses) sans flatterie.\\n3. **Résolution** : produit la Spec Finale Durcie prête à coder dans `Download/LayaOmni/Skills/`."
            )
        }

        // Phase 1 : Éléphant rédige le draft de spécification (FAST_ECONOMY)
        val elephantPrompt = """
[MODE ÉLÉPHANT — ARCHITECTE PRINCIPAL]
Ne génère PAS de code final. Rédige une Spécification Technique / RFC concise, autonome et rigoureuse (800-1200 mots max) pour :
"$input"

Sections obligatoires :
1. Objectif & Périmètre (In / Out of Scope)
2. Architecture, Contrats, API Android/Système & Permissions exactes
3. Flux de données, Consommation RAM/ROM/Batterie & États
4. Risques techniques, Edge Cases & Critères d'acceptation vérifiables
""".trimIndent()

        val draftRes = ctx.aiRouter.generate(
            elephantPrompt,
            mode = AiMode.FAST_ECONOMY,
            temperature = 0.2,
            history = emptyList(),
            keepLocalConversation = false
        ).getOrElse { return SkillResult.Error("Phase Éléphant échouée : ${it.message}") }

        val specDraft = draftRes.text

        // Phase 2 : Panel Goldfish STRICTEMENT STATELESS (mémoire zéro, 0 historique, sans collision multi-requêtes)
        val goldfishSys = "Tu es un panel de 3 agents Goldfish sans AUCUNE mémoire préalable du projet. Ne flatte jamais l'auteur. Audite uniquement le document fourni ci-dessous."
        val goldfishPrompt = """
SPÉCIFICATION À AUDITER À FROID (mémoire zéro) :

${specDraft.take(14_000)}

Produis 3 audits courts et impitoyables :
### Goldfish #1 — Test de Compréhension Pure
Reformule brièvement l'architecture comprise depuis la spec seule, puis liste CHAQUE ambiguïté ou décision manquante qui empêcherait de coder sans deviner.
### Goldfish #2 — Chasseur d'Edge Cases & Défaillances
Liste les cas limites, restrictions OS/Constructeur, pannes RAM/Batterie/Réseau et conditions de course non couverts.
### Goldfish #3 — Audit Hypothèses Cachées & Sécurité
Identifie toutes les hypothèses implicites non vérifiées, permissions manquantes et risques sécurité.
""".trimIndent()

        val critiquesText = ctx.aiRouter.generate(
            prompt = goldfishPrompt,
            systemInstruction = goldfishSys,
            mode = AiMode.FAST_ECONOMY,
            temperature = 0.1,
            history = emptyList(),
            keepLocalConversation = false
        ).fold({ it.text }, { "Audit Goldfish indisponible : ${it.message}" })

        // Phase 3 : Résolution par l'Éléphant -> Spec Durcie v1.0
        val resolvePrompt = """
[MODE ÉLÉPHANT — RÉSOLUTION FINALE]
Intègre toutes les failles valides relevées par le panel Goldfish, lève chaque ambiguïté et produis la **Spécification Finale Durcie v1.0** prête pour implémentation (avec une section finale 'Décisions & Failles résolues' et le plan d'implémentation étape par étape).

SPEC INITIALE :
${specDraft.take(10_000)}

AUDITS GOLDFISH :
${critiquesText.take(10_000)}
""".trimIndent()

        val finalSpec = ctx.aiRouter.generate(
            resolvePrompt,
            mode = AiMode.FAST_ECONOMY,
            temperature = 0.15,
            history = emptyList(),
            keepLocalConversation = false
        ).getOrElse { return SkillResult.Error("Résolution Éléphant échouée : ${it.message}") }

        val fullReport = buildString {
            append("# Elephant-Goldfish Spec — ${input.take(55)}\\n\\n")
            append("## 1. Spécification Finale Durcie (Éléphant v1.0)\\n")
            append(finalSpec.text).append("\\n\\n---\\n")
            append("## 2. Audit du Panel Goldfish (Stateless • Mémoire Zéro)\\n")
            append(critiquesText)
        }

        val slug = input.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(28).ifBlank { "spec" }
        val outFile = File(ctx.storageGuard.skillsDir, "EGM_${slug}_${System.currentTimeMillis() / 1000}.md")
        outFile.writeText(fullReport, Charsets.UTF_8)

        return SkillResult.Markdown(
            "Elephant-Goldfish Model (EGM)",
            "$fullReport\\n\\n📁 Sauvegardé : Download/LayaOmni/Skills/${outFile.name}",
            finalSpec.modelUsed
        )
    }
}

'''
t2 = t2[:s_idx] + new_egm + t2[e_idx:]
open(p2, "w", encoding="utf-8").write(t2)
print("BuiltInNativeSkills.kt OK")

# 3. PolyglotCoderEngine.kt : FAST_ECONOMY pour éviter les timeouts 75s des modèles thinking
p3 = "app/src/main/java/com/bennoura/laya/skills/coder/PolyglotCoderEngine.kt"
t3 = open(p3, encoding="utf-8").read()
t3 = t3.replace("mode = AiMode.HIGH_QUALITY", "mode = AiMode.FAST_ECONOMY")
open(p3, "w", encoding="utf-8").write(t3)
print("PolyglotCoderEngine.kt OK")

# 4. LayaViewModel.kt + AssistantScreen.kt : affiche progressText pendant l'exécution d'un skill
p4 = "app/src/main/java/com/bennoura/laya/ui/LayaViewModel.kt"
t4 = open(p4, encoding="utf-8").read()
t4 = t4.replace(
    "            if (curSkill != null) {\n                val res = c.skillRegistry.executeSkillById(curSkill.id, effectivePrompt, c.skillContext)",
    "            if (curSkill != null) {\n                _progressText.value = \"Exécution : ${curSkill.name}...\"\n                val res = c.skillRegistry.executeSkillById(curSkill.id, effectivePrompt, c.skillContext)\n                _progressText.value = null"
)
t4 = t4.replace(
    "            val res = c.skillRegistry.executeSkillById(skillId, arg, c.skillContext)",
    "            _progressText.value = \"Exécution : ${skillEntity?.name ?: skillId}...\"\n            val res = c.skillRegistry.executeSkillById(skillId, arg, c.skillContext)\n            _progressText.value = null"
)
open(p4, "w", encoding="utf-8").write(t4)
print("LayaViewModel.kt OK")

p5 = "app/src/main/java/com/bennoura/laya/ui/screens/AssistantScreen.kt"
t5 = open(p5, encoding="utf-8").read()
t5 = t5.replace(
    "    val busy by vm.busy.collectAsState()",
    "    val busy by vm.busy.collectAsState()\n    val prog by vm.progressText.collectAsState()"
)
t5 = t5.replace(
    "        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 3.dp))",
    "        prog?.let { Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp)) }\n        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 3.dp))"
)
open(p5, "w", encoding="utf-8").write(t5)
print("AssistantScreen.kt OK")

# 5. ScienceScreen.kt : chip Akinator sur 1 ligne + rendu gras propre sans **
p6 = "app/src/main/java/com/bennoura/laya/ui/screens/ScienceScreen.kt"
t6 = open(p6, encoding="utf-8").read()
t6 = t6.replace(
    'label = { Text("🧠 Par Symptômes (Akinator)") }',
    'label = { Text("🧠 Akinator Symptômes") }'
)
t6 = t6.replace(
    "import androidx.compose.ui.unit.dp",
    "import androidx.compose.ui.text.AnnotatedString\nimport androidx.compose.ui.text.SpanStyle\nimport androidx.compose.ui.text.buildAnnotatedString\nimport androidx.compose.ui.text.font.FontWeight\nimport androidx.compose.ui.unit.dp"
)
t6 = t6.replace(
    "@Composable\nfun ScienceScreen(vm: LayaViewModel) {",
    """private fun scienceMdStyled(raw: String): AnnotatedString = buildAnnotatedString {
    val clean = raw.replace(Regex("^#{1,3}\\\\s*", RegexOption.MULTILINE), "")
    var idx = 0
    for (m in Regex(\"\"\"\\*\\*(.+?)\\*\\*\"\"\").findAll(clean)) {
        append(clean.substring(idx, m.range.first))
        val start = length
        append(m.groupValues[1])
        addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
        idx = m.range.last + 1
    }
    if (idx < clean.length) append(clean.substring(idx))
}

@Composable
fun ScienceScreen(vm: LayaViewModel) {"""
)
t6 = t6.replace(
    "Text(aiTxt, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))",
    "Text(scienceMdStyled(aiTxt), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))"
)
t6 = t6.replace(
    "Text(rec.toDetailedMarkdown(), style = MaterialTheme.typography.bodySmall)",
    "Text(scienceMdStyled(rec.toDetailedMarkdown()), style = MaterialTheme.typography.bodySmall)"
)
open(p6, "w", encoding="utf-8").write(t6)
print("ScienceScreen.kt OK")
PY