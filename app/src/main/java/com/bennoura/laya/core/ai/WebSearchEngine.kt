package com.bennoura.laya.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

/**
 * Recherche structurée : Tavily si une clé est disponible, puis API officielle
 * Wikipédia FR comme repli sans clé (notamment en cas de quota/réseau Tavily).
 */
internal object WebSearchEngine {
    private const val TAVILY_URL = "https://api.tavily.com/search"
    private const val WIKIPEDIA_API_URL = "https://fr.wikipedia.org/w/api.php"
    private const val USER_AGENT = "LayaOmni/1.0 (Android; recherche documentaire)"

    private val json = Json { ignoreUnknownKeys = true }

    internal fun buildTavilyRequest(query: String, apiKey: String): Request {
        val payload = kotlinx.serialization.json.buildJsonObject {
            put("query", JsonPrimitive(query.trim()))
            put("search_depth", JsonPrimitive("basic"))
            put("max_results", JsonPrimitive(4))
            put("include_answer", JsonPrimitive(true))
        }.toString()
        return Request.Builder()
            .url(TAVILY_URL)
            .header("Authorization", "Bearer " + apiKey.trim())
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
    }

    internal fun parseTavilyResponse(payload: String): String = runCatching {
        val root = json.parseToJsonElement(payload).jsonObject
        val answer = root["answer"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val results = root["results"] as? JsonArray ?: JsonArray(emptyList())
        val output = mutableListOf<String>()
        if (answer.isNotBlank()) output += "Synthèse Tavily : " + answer
        results.take(4).forEach { item ->
            val result = item as? JsonObject ?: return@forEach
            val title = result["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val url = result["url"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val content = result["content"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (title.isNotBlank() || url.isNotBlank() || content.isNotBlank()) {
                output += listOf(title, url, content).filter { it.isNotBlank() }.joinToString("\n")
            }
        }
        output.joinToString("\n\n").take(4000)
    }.getOrDefault("")

    internal fun buildWikipediaSearchRequest(query: String): Request {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = WIKIPEDIA_API_URL +
            "?action=query&list=search&srsearch=" + encoded +
            "&format=json&utf8=1"
        return Request.Builder().url(url).header("User-Agent", USER_AGENT)
            .header("Accept", "application/json").get().build()
    }

    internal fun parseWikipediaPageIds(payload: String): List<String> = runCatching {
        val root = json.parseToJsonElement(payload).jsonObject
        val results = root["query"]?.jsonObject?.get("search") as? JsonArray ?: JsonArray(emptyList())
        results.take(3).mapNotNull { item ->
            item.jsonObject["pageid"]?.jsonPrimitive?.contentOrNull
        }
    }.getOrDefault(emptyList())

    internal fun buildWikipediaExtractRequest(pageIds: List<String>): Request {
        val encodedIds = URLEncoder.encode(pageIds.take(3).joinToString("|"), "UTF-8")
        val url = WIKIPEDIA_API_URL +
            "?action=query&prop=extracts&exintro=1&explaintext=1&pageids=" + encodedIds +
            "&format=json&utf8=1"
        return Request.Builder().url(url).header("User-Agent", USER_AGENT)
            .header("Accept", "application/json").get().build()
    }

    internal fun parseWikipediaExtractResponse(payload: String): String = runCatching {
        val root = json.parseToJsonElement(payload).jsonObject
        val pages = root["query"]?.jsonObject?.get("pages")?.jsonObject ?: JsonObject(emptyMap())
        val output = mutableListOf<String>()
        pages.values.take(3).forEach { value ->
            val page = value.jsonObject
            val title = page["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val pageId = page["pageid"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val extract = page["extract"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (title.isNotBlank() && extract.isNotBlank()) {
                output += title + "\nhttps://fr.wikipedia.org/?curid=" + pageId + "\n" + extract
            }
        }
        output.joinToString("\n\n").take(4000)
    }.getOrDefault("")

    internal fun search(client: OkHttpClient, query: String, apiKey: String): String {
        val cleanQuery = query.replace(Regex("\\s+"), " ").trim().take(240)
        if (cleanQuery.isBlank()) return ""
        if (apiKey.isNotBlank()) {
            val tavily = runCatching {
                client.newCall(buildTavilyRequest(cleanQuery, apiKey)).execute().use { response ->
                    if (response.isSuccessful) parseTavilyResponse(response.body?.string().orEmpty()) else ""
                }
            }.getOrDefault("")
            if (tavily.isNotBlank()) return tavily
        }
        return searchWikipedia(client, cleanQuery)
    }

    private fun searchWikipedia(client: OkHttpClient, query: String): String = runCatching {
        val searchPayload = client.newCall(buildWikipediaSearchRequest(query)).execute().use { response ->
            if (response.isSuccessful) response.body?.string().orEmpty() else ""
        }
        val pageIds = parseWikipediaPageIds(searchPayload)
        if (pageIds.isEmpty()) return@runCatching ""
        val extractsPayload = client.newCall(buildWikipediaExtractRequest(pageIds)).execute().use { response ->
            if (response.isSuccessful) response.body?.string().orEmpty() else ""
        }
        parseWikipediaExtractResponse(extractsPayload)
    }.getOrDefault("")
}
