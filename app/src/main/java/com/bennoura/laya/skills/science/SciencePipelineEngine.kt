package com.bennoura.laya.skills.science

import android.util.Xml
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.ScienceReportDao
import com.bennoura.laya.core.db.ScienceReportEntity
import com.bennoura.laya.core.pdf.NativePdfRenderer
import com.bennoura.laya.core.security.SecretVault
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

class SciencePipelineEngine(
    private val http: OkHttpClient,
    private val vault: SecretVault,
    private val aiRouter: UnifiedAiRouter,
    private val reportDao: ScienceReportDao,
    private val pdfRenderer: NativePdfRenderer,
    private val storageGuard: StorageGuard
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Pipeline scientifique autonome (Loisir, strictement isolé du CV). */
    suspend fun runResearch(rawQuery: String, deliverableType: String = "Synthese_Scientifique", onProgress: (String) -> Unit): Result<ScienceReportEntity> =
        withContext(Dispatchers.IO) {
            if (rawQuery.isBlank()) return@withContext Result.failure(IllegalArgumentException("Requête vide."))
            onProgress("1/3 Traduction multilingue...")
            val trJson = aiRouter.generate(
                "Traduis cette requête scientifique en anglais (en), français (fr) et russe (ru). JSON strict: {\"en\":\"...\",\"fr\":\"...\",\"ru\":\"...\"} pour : \"$rawQuery\"",
                mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0
            ).getOrNull()
            val trObj = trJson?.let { runCatching { json.parseToJsonElement(it.text).jsonObject }.getOrNull() }
            val enQ = trObj?.get("en")?.jsonPrimitive?.content ?: rawQuery
            val frQ = trObj?.get("fr")?.jsonPrimitive?.content ?: rawQuery
            val ruQ = trObj?.get("ru")?.jsonPrimitive?.content ?: enQ

            onProgress("2/3 Moisson parallèle (6 bases)...")
            val allDocs = listOf(
                async { fetchArxiv(enQ) }, async { fetchOpenAlex(enQ) }, async { fetchHal(frQ) },
                async { fetchZenodo(enQ) }, async { fetchSemanticScholar(enQ) }, async { fetchCyberLeninka(ruQ) }
            ).awaitAll().flatten()

            val dedup = linkedMapOf<String, ScienceDoc>()
            for (d in allDocs) {
                val k = d.title.lowercase().replace(Regex("\\W+"), "")
                if (k.length > 6 && k !in dedup && d.summary.isNotBlank()) dedup[k] = d
            }
            val corpusDocs = dedup.values.take(60)
            if (corpusDocs.isEmpty()) return@withContext Result.failure(IllegalStateException("Aucun document exploitable trouvé."))

            val corpusText = corpusDocs.joinToString("\n\n") { "=== [DOC:${it.id} | ${it.repo}] ===\nTitre: ${it.title}\nRésumé: ${it.summary.take(1100)}" }.take(95_000)
            onProgress("3/3 Synthèse (${corpusDocs.size} docs)...")
            val instruction = when (deliverableType) {
                "Brevet_PCT" -> "Rédige un projet de dépôt de brevet PCT/OMPI (Titre, Domaine, État de la technique, Exposé, Revendications, Abrégé) citant [DOC:...]."
                "Norme_ISO" -> "Rédige une spécification technique normative ISO/IEC structurée citant [DOC:...]."
                "ASD_STE100" -> "Write technical documentation strictly following ASD-STE100 simplified English citing [DOC:...]."
                else -> "Rédige une Synthèse Scientifique complète (Lois unificatrices Macro, Équations/Paramètres Micro, Verrous, Perspectives) citant [DOC:...]."
            }
            val synthRes = aiRouter.generate("$instruction\n\nCORPUS (${corpusDocs.size} docs) :\n$corpusText", mode = AiMode.HIGH_QUALITY, temperature = 0.25)
                .getOrElse { return@withContext Result.failure(it) }

            val slug = rawQuery.replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(28).ifBlank { "science" }
            val reportId = sha16("$rawQuery|$deliverableType|${System.currentTimeMillis()}")
            val mdFile = File(storageGuard.scienceExportsDir, "${deliverableType}_$slug.md")
            val pdfFile = File(storageGuard.scienceExportsDir, "${deliverableType}_$slug.pdf")
            mdFile.writeText("# $deliverableType — $rawQuery\n\n*Corpus : ${corpusDocs.size} publications*\n\n${synthRes.text}\n", Charsets.UTF_8)
            pdfRenderer.renderHtmlToA4Pdf(markdownToHtml(deliverableType, rawQuery, synthRes.text), pdfFile)

            val entity = ScienceReportEntity(reportId, rawQuery, corpusDocs.size, corpusText.length / 4, mdFile.absolutePath, pdfFile.absolutePath, synthRes.text.take(400))
            reportDao.upsert(entity)
            Result.success(entity)
        }

    private fun fetchArxiv(q: String): List<ScienceDoc> = runCatching {
        val clean = q.split("+").joinToString(" AND ") { "all:${enc(it.trim())}" }
        val xml = getText("https://export.arxiv.org/api/query?search_query=$clean&max_results=15") ?: return@runCatching emptyList()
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

    private fun fetchOpenAlex(q: String): List<ScienceDoc> = runCatching {
        val key = vault.getOpenAlexKey()?.trim().orEmpty()
        val keyParam = if (key.isNotBlank()) "&api_key=$key" else "&mailto=laya.app@proton.me"
        val raw = getText("https://api.openalex.org/works?filter=title_and_abstract.search:${enc(q.replace("+", " "))}&per-page=15$keyParam") ?: return@runCatching emptyList()
        json.parseToJsonElement(raw).jsonObject["results"]?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject; val t = o["title"]?.jsonPrimitive?.content.orEmpty()
            val abs = o["abstract_inverted_index"]?.jsonObject?.entries?.flatMap { (w, p) -> p.jsonArray.map { it.jsonPrimitive.int to w } }?.sortedBy { it.first }?.joinToString(" ") { it.second }.orEmpty()
            if (t.isBlank()) null else ScienceDoc(o["id"]?.jsonPrimitive?.content?.substringAfterLast('/').orEmpty(), "OpenAlex", t, abs, o["id"]?.jsonPrimitive?.content.orEmpty())
        }
    }.getOrDefault(emptyList())

    private fun fetchHal(q: String): List<ScienceDoc> = runCatching {
        val raw = getText("https://api.archives-ouvertes.fr/search/?q=${enc(q.replace("+", " AND "))}&rows=15&wt=json&fl=title_s,abstract_s,uri_s") ?: return@runCatching emptyList()
        json.parseToJsonElement(raw).jsonObject["response"]?.jsonObject?.get("docs")?.jsonArray.orEmpty().mapNotNull { el ->
            val o = el.jsonObject; val t = o["title_s"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content.orEmpty()
            val a = o["abstract_s"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content.orEmpty(); val u = o["uri_s"]?.jsonPrimitive?.content.orEmpty()
            if (t.isBlank()) null else ScienceDoc(sha16(u + t), "HAL", t, a, u)
        }
    }.getOrDefault(emptyList())

    private fun fetchZenodo(q: String): List<ScienceDoc> = runCatching {
        val raw = getText("https://zenodo.org/api/records?q=${enc(q.replace("+", " "))}&type=publication&size=12") ?: return@runCatching emptyList()
        json.parseToJsonElement(raw).jsonObject["hits"]?.jsonObject?.get("hits")?.jsonArray.orEmpty().mapNotNull { el ->
            val m = el.jsonObject["metadata"]?.jsonObject ?: return@mapNotNull null
            val t = m["title"]?.jsonPrimitive?.content.orEmpty(); val d = m["description"]?.jsonPrimitive?.content.orEmpty().replace(Regex("<[^>]+>"), " ")
            if (t.isBlank()) null else ScienceDoc("Zenodo_${el.jsonObject["id"]?.jsonPrimitive?.content}", "Zenodo", t, d, "")
        }
    }.getOrDefault(emptyList())

    private fun fetchSemanticScholar(q: String): List<ScienceDoc> = runCatching {
        val raw = getText("https://api.semanticscholar.org/graph/v1/paper/search?query=${enc(q.replace("+", " "))}&limit=12&fields=title,abstract,url") ?: return@runCatching emptyList()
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

    private fun getText(url: String) = runCatching { http.newCall(Request.Builder().url(url).header("User-Agent", "LayaScience/1.0").build()).execute().use { if (it.isSuccessful) it.body?.string() else null } }.getOrNull()
    private fun markdownToHtml(title: String, query: String, md: String): String {
        val bodyHtml = md.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").lines().joinToString("<br>") { ln ->
            when { ln.startsWith("### ") -> "<h3>${ln.removePrefix("### ")}</h3>"; ln.startsWith("## ") -> "<h2>${ln.removePrefix("## ")}</h2>"; ln.startsWith("# ") -> "<h1>${ln.removePrefix("# ")}</h1>"; else -> ln.replace(Regex("\\*\\*(.+?)\\*\\*"), "<b>$1</b>") }
        }
        return "<html><body style='font-family:sans-serif;font-size:11px;margin:28px;color:#111'><h1 style='color:#143468'>$title — $query</h1><hr>$bodyHtml</body></html>"
    }
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun sha16(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
}
