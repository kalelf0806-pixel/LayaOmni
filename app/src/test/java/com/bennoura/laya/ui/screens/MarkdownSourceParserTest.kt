package com.bennoura.laya.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MarkdownSourceParserTest {
    @Test
    fun extractsMarkdownLinksBareUrlsAndInternalDocumentReferences() {
        val sources = extractMarkdownSources(
            "[Article](https://arxiv.org/abs/1234)\nhttps://example.org/report.pdf. [DOC:LOCAL_1_notes.pdf]"
        )
        assertTrue(sources.any { it.label == "Article" && it.url == "https://arxiv.org/abs/1234" })
        assertTrue(sources.any { it.url == "https://example.org/report.pdf" })
        val document = sources.first { it.label == "DOC: LOCAL_1_notes.pdf" }
        assertNull(document.url)
    }

    @Test
    fun doesNotDuplicateMarkdownLinkAsBareUrl() {
        val sources = extractMarkdownSources("[Article](https://example.org/paper)")
        assertEquals(1, sources.count { it.url == "https://example.org/paper" })
    }
}
