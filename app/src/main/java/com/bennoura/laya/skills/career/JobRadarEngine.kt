package com.bennoura.laya.skills.career

import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.security.SecretVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.security.MessageDigest

@Serializable
data class JobProfileConfig(
    val locations: List<String> = listOf("paris", "75", "ile-de-france", "velizy", "saclay", "remote"),
    val mustHaveAny: List<String> = listOf(
        "chef de projet", "technical project manager", "program manager", "scrum master",
        "amoa", "architecte", "system architect", "ai", "ia", "machine learning",
        "computer vision", "python", "c++", "embedded", "embarque", "iot"
    ),
    val boostKeywords: List<String> = listOf("senior", "lead", "llm", "rag", "linux", "agile", "jira", "doors", "matlab", "simulink"),
    val excludeKeywords: List<String> = listOf("stage", "stagiaire", "alternance", "apprentissage", "junior", "commercial", "comptable", "sales"),
    val keywordWeights: Map<String, Int> = mapOf(
        "google cloud" to 9, "vertex ai" to 9, "chef de projet" to 7,
        "technical project manager" to 7, "system architect" to 7,
        "llm" to 6, "rag" to 6, "python" to 5, "c++" to 5
    )
)

data class RawOffer(val source: String, val title: String, val company: String, val location: String, val url: String, val summary: String)

class JobRadarEngine(private val http: OkHttpClient, private val jobDao: JobDao, private val vault: SecretVault) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun scanAndStore(extraQuery: String = "", minScore: Int = 7, config: JobProfileConfig = JobProfileConfig()): Int =
        withContext(Dispatchers.IO) {
            val knownUids = jobDao.getAllKnownUids().toHashSet()
            val rawOffers = mutableListOf<RawOffer>()
            val queries = buildList {
                if (extraQuery.isNotBlank()) add(extraQuery.trim())
                addAll(listOf("chef de projet ia", "technical project manager", "architecte systeme ia", "architecte logiciel python"))
            }.distinct()

            rawOffers += fetchHelloWork(queries.take(3))
            rawOffers += fetchFreeWork(queries.take(4))
            rawOffers += fetchArbeitnow(2)
            rawOffers += fetchFranceTravail(extraQuery)

            val extraTokens = extraQuery.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
            val candidates = mutableListOf<JobEntity>()

            for (offer in rawOffers) {
                val uid = sha16(offer.url.ifBlank { offer.title + offer.company })
                if (uid in knownUids) continue
                knownUids.add(uid)

                val hay = "${offer.title} ${offer.company} ${offer.location} ${offer.summary}".lowercase()
                if (config.excludeKeywords.any { hasWord(hay, it) }) continue

                val locOk = config.locations.isEmpty() || config.locations.any { it.lowercase() in hay }
                val hits = config.mustHaveAny.filter { hasWord(hay, it) }
                if (hits.isEmpty() || (!locOk && hits.size < 2)) continue

                var score = hits.size * 2 + if (locOk) 3 else 0
                score += config.boostKeywords.count { hasWord(hay, it) }
                score += config.keywordWeights.entries.sumOf { (kw, w) -> if (hasWord(hay, kw)) w / 2 else 0 }
                score += extraTokens.count { it in hay } * 2

                if (score >= minScore) {
                    candidates += JobEntity(uid, offer.source, offer.title, offer.company, offer.location, offer.url, offer.summary.take(1500), hits.joinToString(", "), score, JobStatus.NEW)
                }
            }
            val top = candidates.sortedByDescending { it.score }.take(20)
            if (top.isNotEmpty()) jobDao.insertNewJobs(top)
            jobDao.purgeOldIgnored(System.currentTimeMillis() - 30L * 86_400_000L)
            top.size
        }

    private fun fetchHelloWork(queries: List<String>): List<RawOffer> = buildList {
        val seen = hashSetOf<String>()
        for (q in queries) {
            val url = "https://www.hellowork.com/fr-fr/emploi/recherche.html?k=${enc(q)}&l=Paris"
            val html = getText(url) ?: continue
            for (a in Jsoup.parse(html, url).select("a[href*=/emplois/]")) {
                val href = a.absUrl("href"); val title = a.text().trim()
                if (href.endsWith(".html") && title.length > 4 && seen.add(href)) add(RawOffer("hellowork", title, "", "Paris", href, "$title - Paris - $q"))
            }
        }
    }

    private fun fetchFreeWork(queries: List<String>): List<RawOffer> = buildList {
        val seen = hashSetOf<String>()
        for (q in queries) {
            val url = "https://www.free-work.com/fr/tech-it/jobs?query=${enc(q)}&location=paris"
            val html = getText(url) ?: continue
            for (a in Jsoup.parse(html, url).select("a[href*=/fr/tech-it/job-mission/]")) {
                val href = a.absUrl("href").substringBefore('#').substringBefore('?')
                val title = a.text().trim().ifEmpty { href.trimEnd('/').substringAfterLast('/').replace('-', ' ') }
                if (title.length > 3 && seen.add(href)) add(RawOffer("freework", title, "", "Paris / IDF", href, "$title - $q"))
            }
        }
    }

    private fun fetchArbeitnow(maxPages: Int): List<RawOffer> = buildList {
        for (p in 1..maxPages) {
            val raw = getText("https://www.arbeitnow.com/api/job-board-api?page=$p") ?: break
            val rows = runCatching { json.parseToJsonElement(raw).jsonObject["data"]?.jsonArray }.getOrNull() ?: break
            for (el in rows) {
                val o = el.jsonObject
                val t = o["title"]?.jsonPrimitive?.content.orEmpty().trim(); val u = o["url"]?.jsonPrimitive?.content.orEmpty().trim()
                if (t.isNotEmpty() && u.isNotEmpty()) {
                    add(RawOffer("arbeitnow", t, o["company_name"]?.jsonPrimitive?.content.orEmpty().trim(), o["location"]?.jsonPrimitive?.content.orEmpty().trim(), u, Jsoup.parse(o["description"]?.jsonPrimitive?.content.orEmpty()).text().take(800)))
                }
            }
        }
    }

    private fun fetchFranceTravail(extraQuery: String): List<RawOffer> {
        val id = vault.getFtClientId()?.trim().orEmpty(); val sec = vault.getFtClientSecret()?.trim().orEmpty()
        if (id.isBlank() || sec.isBlank()) return emptyList()
        val tokBody = FormBody.Builder().add("grant_type", "client_credentials").add("client_id", id).add("client_secret", sec).add("scope", "api_offresdemploiv2 o2dsoffre").build()
        val token = runCatching {
            http.newCall(Request.Builder().url("https://entreprise.francetravail.fr/connexion/oauth2/access_token?realm=%2Fpartenaire").post(tokBody).build()).execute().use { r ->
                if (!r.isSuccessful) "" else json.parseToJsonElement(r.body?.string().orEmpty()).jsonObject["access_token"]?.jsonPrimitive?.content.orEmpty()
            }
        }.getOrDefault("")
        if (token.isBlank()) return emptyList()
        val q = extraQuery.ifBlank { "chef de projet IA Python C++" }
        val raw = getText("https://api.francetravail.fr/partenaire/offresdemploi/v2/offres/search?departement=75&motsCles=${enc(q)}", mapOf("Authorization" to "Bearer $token")) ?: return emptyList()
        return runCatching { json.parseToJsonElement(raw).jsonObject["resultats"]?.jsonArray }.getOrNull().orEmpty().mapNotNull { el ->
            val o = el.jsonObject; val oid = o["id"]?.jsonPrimitive?.content.orEmpty(); val t = o["intitule"]?.jsonPrimitive?.content.orEmpty().trim()
            if (t.isBlank()) null else RawOffer("france_travail", t, o["entreprise"]?.jsonObject?.get("nom")?.jsonPrimitive?.content.orEmpty(), o["lieuTravail"]?.jsonObject?.get("libelle")?.jsonPrimitive?.content.orEmpty(), if (oid.isNotEmpty()) "https://candidat.francetravail.fr/offres/recherche/detail/$oid" else "", Jsoup.parse(o["description"]?.jsonPrimitive?.content.orEmpty()).text().take(1200))
        }
    }

    private fun getText(url: String, headers: Map<String, String> = emptyMap()): String? = runCatching {
        val b = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Linux; Android 15) Mobile Safari/537.36")
        headers.forEach { (k, v) -> b.header(k, v) }
        http.newCall(b.build()).execute().use { if (it.isSuccessful) it.body?.string() else null }
    }.getOrNull()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun hasWord(hay: String, kw: String) = Regex("""(?<!\w)${Regex.escape(kw.lowercase())}(?!\w)""").containsMatchIn(hay)
    private fun sha16(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
}
