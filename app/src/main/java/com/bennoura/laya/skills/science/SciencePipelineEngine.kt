package com.bennoura.laya.skills.science

import android.util.Xml
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.ScienceReportDao
import com.bennoura.laya.core.db.ScienceReportEntity
import com.bennoura.laya.core.pdf.NativePdfRenderer
import com.bennoura.laya.core.storage.StorageGuard
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.net.URLEncoder
import java.security.MessageDigest

data class ScienceDoc(val id: String, val repo: String, val title: String, val summary: String, val url: String)
data class LocalSourceDoc(val name: String, val text: String)

/** Les sept formats sont indépendants du débat interdisciplinaire. */
enum class ScienceDeliverableType(val id: String, val label: String, val instruction: String) {
    SYNTHESIS("Synthese_Scientifique", "Synthèse Scientifique",
        "Produis un état de l'art structuré : lois macro, paramètres et équations micro, verrous, limites et perspectives. Distingue faits établis et hypothèses. Chaque affirmation issue du corpus doit porter une citation [DOC:ID]."),
    PCT_PATENT("Brevet_PCT", "Brevet PCT",
        "Rédige une structure mémoire descriptive OMPI/PCT : domaine technique ; état de la technique antérieure sourcé [DOC:ID] ; problème technique ; exposé détaillé de l'invention ; revendications indépendantes et dépendantes ; abrégé. N'invente ni nouveauté juridique ni antériorité non vérifiée."),
    ISO_STANDARD("Norme_ISO", "Norme ISO/IEC",
        "Rédige une spécification normative structurée ISO/IEC : domaine d'application ; références normatives ; termes et définitions ; exigences techniques mesurables et vérifiables ; méthodes d'essai ; critères de conformité. Identifie explicitement les exigences proposées qui ne sont pas des clauses ISO officielles."),
    ASD_STE100("ASD_STE100", "ASD-STE100",
        "Write technical maintenance and operating documentation in strict ASD-STE100 Simplified Technical English. Use short sentences (normally no more than 20 words), active voice, present tense, one instruction per sentence, one action per step, and one unambiguous term for each component. Use approved ASD-STE100 controlled vocabulary and approved verb forms; do not invent approved status. Avoid idioms, contractions, phrasal verbs, noun strings, vague terms, synonyms for the same component, and unnecessary modifiers. If an essential term cannot be verified against the controlled vocabulary, mark it NEEDS TERMINOLOGY REVIEW. Keep warnings and cautions explicit. Cite source claims as [DOC:ID]."),
    EXPERIMENTAL_PROTOCOL("Protocole_Experimental", "Protocole Expérimental",
        "Rédige un protocole de laboratoire reproductible : hypothèse testée ; montage et instrumentation ; groupe témoin et variables contrôlées ; procédure pas à pas ; étalonnage et traçabilité métrologique ; évaluation des incertitudes de type A et B ; incertitude-type composée, incertitude élargie et facteur de couverture lorsque les données le permettent ; critères quantitatifs de validation ou rejet ; sécurité laboratoire, risques et mesures de protection. Donne les équations de propagation adaptées, les unités SI et les chiffres significatifs justifiés. Sépare valeurs documentées et paramètres à déterminer."),
    LITERATURE_REVIEW("Revue_Litterature", "Revue de Littérature",
        "Rédige une revue comparative rigoureuse des articles du corpus [DOC:ID] : matrice des méthodologies, métriques chiffrées réellement rapportées, tailles d'échantillon, biais expérimentaux, limites, convergences et contradictions. N'invente aucune métrique absente ; indique « non rapporté » si nécessaire."),
    REAL_WORLD_SOLUTION("Solution_Monde_Reel", "Solution Monde Réel",
        "Propose un transfert technologique concret vers l'ingénierie ou l'industrie. Structure obligatoirement : 1) Principe scientifique exploité, sourcé [DOC:ID] ; 2) Architecture d'application concrète et gains chiffrés attendus, en séparant mesures, calculs et estimations ; 3) Contraintes d'industrialisation, coûts, matériaux, limites physiques et risques ; 4) Feuille de route de prototypage et garde-fous de sécurité. N'invente pas de gains mesurés.");

    companion object {
        fun fromId(id: String): ScienceDeliverableType =
            values().firstOrNull { it.id == id } ?: SYNTHESIS
    }
}

class SciencePipelineEngine(
    private val http: OkHttpClient,
    private val aiRouter: UnifiedAiRouter,
    private var reportDao: ScienceReportDao,
    private val pdfRenderer: NativePdfRenderer,
    private val storageGuard: StorageGuard
) {
    /**
     * Bascule Room : quand la base passe de la RAM au disque, le
     * moteur scientifique pointe son reportDao vers la nouvelle base
     * sans être reconstruit.
     */
    fun rebindReportDao(dao: ScienceReportDao) { reportDao = dao }

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        val ALL_SOURCES = listOf("arXiv", "HAL", "Zenodo", "SemanticScholar", "CyberLeninka", "EuropePMC")
        val ALL_DELIVERABLES = ScienceDeliverableType.values().map { it.id }
    }

    suspend fun runResearch(
        rawQuery: String,
        deliverableType: String = "Synthese_Scientifique",
        onProgress: (String) -> Unit
    ): Result<ScienceReportEntity> =
        runMultiResearch(
            rawQuery = rawQuery,
            deliverableTypes = listOf(deliverableType),
            selectedSources = ALL_SOURCES,
            localFiles = emptyList(),
            onProgress = onProgress
        ).map { it.first() }

    suspend fun runMultiResearch(
        rawQuery: String,
        deliverableTypes: List<String>,
        selectedSources: List<String>,
        localFiles: List<LocalSourceDoc>,
        debateEnabled: Boolean = false,
        onProgress: (String) -> Unit
    ): Result<List<ScienceReportEntity>> = withContext(Dispatchers.IO) {
        val queryEff = rawQuery.trim().ifBlank {
            if (localFiles.isNotEmpty()) "Analyse croisée de ${localFiles.size} document(s) locaux" else ""
        }
        if (queryEff.isBlank()) return@withContext Result.failure(IllegalArgumentException("Précise un sujet ou sélectionne au moins un fichier."))
        val deliverables = deliverableTypes.ifEmpty { listOf("Synthese_Scientifique") }
        val sources = selectedSources

        try {
            val harvestedDocs = mutableListOf<ScienceDoc>()
            if (sources.isNotEmpty() && rawQuery.isNotBlank()) {
                onProgress("1/3 Traduction multilingue (Gemini)...")
                val trJson = aiRouter.generate(
                    "Traduis cette requête scientifique en anglais (en), français (fr) et russe (ru). JSON strict: {\"en\":\"...\",\"fr\":\"...\",\"ru\":\"...\"} pour : \"$rawQuery\"",
                    mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0, allowLocalFallback = false
                ).getOrNull()

                val trObj = trJson?.let { runCatching { json.parseToJsonElement(it.text).jsonObject }.getOrNull() }
                val enQ = trObj?.get("en")?.jsonPrimitive?.content ?: rawQuery
                val frQ = trObj?.get("fr")?.jsonPrimitive?.content ?: rawQuery
                val ruQ = trObj?.get("ru")?.jsonPrimitive?.content ?: enQ

                onProgress("2/3 Moisson parallèle (${sources.size} base(s))...")
                val jobs = mutableListOf<Deferred<List<ScienceDoc>>>()
                if ("arXiv" in sources) jobs += async { fetchArxiv(enQ) }
                if ("HAL" in sources) jobs += async { fetchHal(frQ) }
                if ("Zenodo" in sources) jobs += async { fetchZenodo(enQ) }
                if ("SemanticScholar" in sources) jobs += async { fetchSemanticScholar(enQ) }
                if ("CyberLeninka" in sources) jobs += async { fetchCyberLeninka(ruQ) }
                if ("EuropePMC" in sources) jobs += async { fetchEuropePmc(enQ) }

                val dedup = linkedMapOf<String, ScienceDoc>()
                for (d in jobs.awaitAll().flatten()) {
                    val k = d.title.lowercase().replace(Regex("\\W+"), "")
                    if (k.length > 6 && k !in dedup && d.summary.isNotBlank()) dedup[k] = d
                }
                harvestedDocs += dedup.values.take(30)
            }

            val localDocs = localFiles.mapIndexed { idx, lf ->
                ScienceDoc("LOCAL_${idx + 1}_${lf.name}", "FichierLocal", lf.name, lf.text.take(4500), "")
            }
            val combined = localDocs + harvestedDocs
            if (combined.isEmpty()) return@withContext Result.failure(IllegalStateException("Aucun document exploitable trouvé."))

            val corpusText = combined.joinToString("\n\n") {
                "=== [DOC:${it.id} | ${it.repo}] ===\nTitre: ${it.title}\nContenu: ${it.summary.take(2200)}"
            }.take(45_000)

            val debateText = if (debateEnabled) {
                onProgress("Débat multi-clés : détection des disciplines...")
                ScienceExpertDebateOrchestrator(aiRouter).run(corpusText, onProgress).getOrElse {
                    ScienceExpertDebatePlan.gracefulUnavailable(it.message ?: "quota ou modèle commun indisponible")
                }
            } else ""
            val created = mutableListOf<ScienceReportEntity>()
            val slug = queryEff.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(26).ifBlank { "science" }
            val atomicDir = File(storageGuard.scienceRecherchesDir, "${slug}_${System.currentTimeMillis() / 1000}").apply { mkdirs() }

            deliverables.forEachIndexed { idx, deliv ->
                onProgress("3/3 Livrable ${idx + 1}/${deliverables.size} ($deliv • ${combined.size} sources)...")
                val instruction = ScienceDeliverableType.fromId(deliv).instruction
                val synthRes = aiRouter.generate(
                    "$instruction\n\nSUJET : $queryEff\nCORPUS (${combined.size} docs) :\n$corpusText",
                    mode = AiMode.HIGH_QUALITY, temperature = 0.25, allowLocalFallback = true
                ).getOrElse { return@withContext Result.failure(it) }

                val fullContent = buildString {
                    if (debateText.isNotBlank()) append("# Débat du Collège d'Experts Scientifiques\n\n").append(debateText).append("\n\n---\n\n")
                    append("# ${ScienceDeliverableType.fromId(deliv).label}\n\n").append(synthRes.text)
                }
                val reportId = sha16("$queryEff|$deliv|${System.currentTimeMillis()}|$idx")
                val mdFile = File(atomicDir, "${deliv}_${slug}.md")
                val pdfFile = File(atomicDir, "${deliv}_${slug}.pdf")
                mdFile.writeText("# $deliv — $queryEff\n\n*Sources : ${combined.size} doc(s) (${localDocs.size} local(aux))*\n\n$fullContent\n", Charsets.UTF_8)
                pdfRenderer.renderMarkdownToPdf("$deliv — $queryEff", fullContent, pdfFile)

                val entity = ScienceReportEntity(reportId, "$queryEff [$deliv]", combined.size, corpusText.length / 4, mdFile.absolutePath, pdfFile.absolutePath, fullContent.take(400))
                reportDao.upsert(entity)
                created += entity
            }
            Result.success(created)
        } finally {
            storageGuard.cleanOrphanedTempFiles()
        }
    }

    private fun fetchArxiv(q: String): List<ScienceDoc> = runCatching {
        val clean = q.split("+").joinToString(" AND ") { "all:${enc(it.trim())}" }
        val xml = getText("https://export.arxiv.org/api/query?search_query=$clean&max_results=12") ?: return@runCatching emptyList()
        val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
        val out = mutableListOf<ScienceDoc>(); var inEntry = false; var tag = ""; var id = ""; var title = ""; var summary = ""; var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> { tag = parser.name; if (tag == "entry") { inEntry = true; id = ""; title = ""; summary = "" } }
                XmlPullParser.TEXT -> if (inEntry) when (tag) { "id" -> id += parser.text; "title" -> title += parser.text; "summary" -> summary += parser.text }
                XmlPullParser.END_TAG -> if (parser.name == "entry" && inEntry) { inEntry = false; out += ScienceDoc(id.substringAfterLast('/').trim(), "arXiv", title.replace(Regex("\\s+"), " ").trim(), summary.replace(Regex("\\s+"), " ").trim(), id.trim()) }
            }
            ev = parser.next()
        }
        out
    }.getOrDefault(emptyList())

    private fun fetchHal(q: String): List<ScienceDoc> = runCatching {
        val raw = getText("https://api.archives-ouvertes.fr/search/?q=${enc(q.replace("+", " AND "))}&rows=12&wt=json&fl=title_s,abstract_s,uri_s") ?: return@runCatching emptyList()
        json.parseToJsonElement(raw).jsonObject["response"]?.jsonObject?.get("docs")?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject; val t = o["title_s"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content.orEmpty()
            val a = o["abstract_s"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content.orEmpty(); val u = o["uri_s"]?.jsonPrimitive?.content.orEmpty()
            if (t.isBlank()) null else ScienceDoc(sha16(u + t), "HAL", t, a, u)
        }
    }.getOrDefault(emptyList())

    private fun fetchZenodo(q: String): List<ScienceDoc> = runCatching {
        val raw = getText("https://zenodo.org/api/records?q=${enc(q.replace("+", " "))}&type=publication&size=10") ?: return@runCatching emptyList()
        json.parseToJsonElement(raw).jsonObject["hits"]?.jsonObject?.get("hits")?.jsonArray.orEmpty().mapNotNull { el ->
            val m = el.jsonObject["metadata"]?.jsonObject ?: return@mapNotNull null
            val t = m["title"]?.jsonPrimitive?.content.orEmpty(); val d = m["description"]?.jsonPrimitive?.content.orEmpty().replace(Regex("<[^>]+>"), " ")
            if (t.isBlank()) null else ScienceDoc("Zenodo_${el.jsonObject["id"]?.jsonPrimitive?.content}", "Zenodo", t, d, "")
        }
    }.getOrDefault(emptyList())

    private fun fetchSemanticScholar(q: String): List<ScienceDoc> = runCatching {
        val raw = getText("https://api.semanticscholar.org/graph/v1/paper/search?query=${enc(q.replace("+", " "))}&limit=10&fields=title,abstract,url") ?: return@runCatching emptyList()
        json.parseToJsonElement(raw).jsonObject["data"]?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject; val t = o["title"]?.jsonPrimitive?.content.orEmpty()
            if (t.isBlank()) null else ScienceDoc(o["paperId"]?.jsonPrimitive?.content.orEmpty(), "SemanticScholar", t, o["abstract"]?.jsonPrimitive?.content.orEmpty(), o["url"]?.jsonPrimitive?.content.orEmpty())
        }
    }.getOrDefault(emptyList())

    private fun fetchCyberLeninka(q: String): List<ScienceDoc> = runCatching {
        val body = """{"mode":"articles","q":"${q.replace("\"", "")}","size":10,"from":0}""".toRequestBody("application/json".toMediaType())
        val raw = http.newCall(Request.Builder().url("https://cyberleninka.ru/api/search").post(body).build()).execute().use { if (it.isSuccessful) it.body?.string() else null } ?: return@runCatching emptyList()
        json.parseToJsonElement(raw).jsonObject["articles"]?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject; val t = o["name"]?.jsonPrimitive?.content.orEmpty().replace(Regex("<[^>]+>"), "")
            if (t.isBlank()) null else ScienceDoc(sha16(t), "CyberLeninka", t, o["annotation"]?.jsonPrimitive?.content.orEmpty().replace(Regex("<[^>]+>"), ""), "")
        }
    }.getOrDefault(emptyList())

    private fun fetchEuropePmc(q: String): List<ScienceDoc> = runCatching {
        val raw = getText("https://www.ebi.ac.uk/europepmc/webservices/rest/search?query=${enc(q.replace("+", " "))}&format=json&pageSize=10&resultType=core") ?: return@runCatching emptyList()
        json.parseToJsonElement(raw).jsonObject["resultList"]?.jsonObject?.get("result")?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject
            val t = o["title"]?.jsonPrimitive?.content.orEmpty()
            val a = o["abstractText"]?.jsonPrimitive?.content.orEmpty()
            val id = o["id"]?.jsonPrimitive?.content.orEmpty()
            if (t.isBlank()) null else ScienceDoc("EPMC_$id", "EuropePMC", t, a, "")
        }
    }.getOrDefault(emptyList())

    private fun getText(url: String) = runCatching { http.newCall(Request.Builder().url(url).header("User-Agent", "LayaScience/1.0").build()).execute().use { if (it.isSuccessful) it.body?.string() else null } }.getOrNull()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun sha16(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
}
