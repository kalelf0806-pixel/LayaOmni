package com.bennoura.laya.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer

class WebSearchEngineTest {
    @Test
    fun tavilyRequestUsesBearerAuthAndExpectedSearchOptions() {
        val request = WebSearchEngine.buildTavilyRequest("histoire de Dijon", "test-tavily-key")
        assertEquals("POST", request.method)
        assertEquals("Bearer test-tavily-key", request.header("Authorization"))
        assertEquals("https://api.tavily.com/search", request.url.toString())

        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val payload = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
        assertEquals("histoire de Dijon", payload["query"]!!.jsonPrimitive.content)
        assertEquals("basic", payload["search_depth"]!!.jsonPrimitive.content)
        assertEquals("4", payload["max_results"]!!.jsonPrimitive.content)
        assertEquals("true", payload["include_answer"]!!.jsonPrimitive.content)
    }

    @Test
    fun tavilyParserReturnsAnswerAndStructuredResultFields() {
        val payload = """
            {
              "answer": "Dijon est la capitale historique de la Bourgogne.",
              "results": [
                {"title":"Dijon — Wikipédia","url":"https://fr.wikipedia.org/wiki/Dijon","content":"Ville de l'est de la France."},
                {"title":"Histoire de Dijon","url":"https://example.org/dijon","content":"Repères historiques."}
              ]
            }
        """.trimIndent()

        val parsed = WebSearchEngine.parseTavilyResponse(payload)
        assertTrue(parsed.contains("Synthèse Tavily"))
        assertTrue(parsed.contains("Dijon est la capitale historique"))
        assertTrue(parsed.contains("https://fr.wikipedia.org/wiki/Dijon"))
        assertTrue(parsed.contains("Ville de l'est de la France."))
    }

    @Test
    fun wikipediaFallbackBuildsOfficialFrenchSearchAndExtractRequests() {
        val search = WebSearchEngine.buildWikipediaSearchRequest("château de Cormatin")
        assertEquals("fr.wikipedia.org", search.url.host)
        assertEquals("query", search.url.queryParameter("action"))
        assertEquals("search", search.url.queryParameter("list"))
        assertEquals("château de Cormatin", search.url.queryParameter("srsearch"))
        assertEquals("json", search.url.queryParameter("format"))
        assertEquals("1", search.url.queryParameter("utf8"))

        val extracts = WebSearchEngine.buildWikipediaExtractRequest(listOf("123", "456", "789", "999"))
        assertEquals("extracts", extracts.url.queryParameter("prop"))
        assertEquals("1", extracts.url.queryParameter("exintro"))
        assertEquals("1", extracts.url.queryParameter("explaintext"))
        assertEquals("123|456|789", extracts.url.queryParameter("pageids"))
    }

    @Test
    fun wikipediaFallbackParsesThreeSearchResultsAndPlainTextExtracts() {
        val searchPayload = """
            {"query":{"search":[
              {"pageid":101,"title":"Dijon"},
              {"pageid":102,"title":"Bourgogne"},
              {"pageid":103,"title":"Ducs de Bourgogne"},
              {"pageid":104,"title":"Résultat ignoré"}
            ]}}
        """.trimIndent()
        assertEquals(listOf("101", "102", "103"), WebSearchEngine.parseWikipediaPageIds(searchPayload))

        val extractPayload = """
            {"query":{"pages":{
              "101":{"pageid":101,"title":"Dijon","extract":"Dijon est une commune française."},
              "102":{"pageid":102,"title":"Bourgogne","extract":"La Bourgogne est une région historique."},
              "103":{"pageid":103,"title":"Ducs de Bourgogne","extract":"Les ducs ont régné sur la région."}
            }}}
        """.trimIndent()
        val parsed = WebSearchEngine.parseWikipediaExtractResponse(extractPayload)
        assertTrue(parsed.contains("https://fr.wikipedia.org/?curid=101"))
        assertTrue(parsed.contains("Dijon est une commune française."))
        assertTrue(parsed.contains("La Bourgogne est une région historique."))
    }
}
