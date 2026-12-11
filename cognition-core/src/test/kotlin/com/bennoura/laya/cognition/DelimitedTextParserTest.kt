package com.bennoura.laya.cognition

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DelimitedTextParserTest {
    @Test
    fun parsesQuotedDelimitersAndEscapedQuotes() {
        assertEquals(
            listOf("ROME", "Métier, spécialisé", "Dire \"bonjour\""),
            DelimitedTextParser.parseRow("ROME,\"Métier, spécialisé\",\"Dire \"\"bonjour\"\"\"", ',')
        )
    }

    @Test
    fun rejectsMalformedQuotePlacementAndUnclosedFields() {
        assertFailsWith<IllegalArgumentException> {
            DelimitedTextParser.parseRow("ROME,nom\"malformé", ',')
        }
        assertFailsWith<IllegalStateException> {
            DelimitedTextParser.parseRow("ROME,\"champ\"suffixe", ',')
        }
        assertFailsWith<IllegalArgumentException> {
            DelimitedTextParser.parseRow("ROME,\"champ", ',')
        }
    }
}
