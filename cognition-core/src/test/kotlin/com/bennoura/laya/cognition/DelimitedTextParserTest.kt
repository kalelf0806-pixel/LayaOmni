package com.bennoura.laya.cognition

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DelimitedTextParserTest {
    @Test
    fun delimiterDetectionIgnoresSeparatorsInsideQuotedHeaderFields() {
        assertEquals(';', DelimitedTextParser.detectDelimiter("code_rome;libelle;note \"a,b\""))
        assertEquals('\t', DelimitedTextParser.detectDelimiter("forme\tlemme\tnote \"a,b;c\""))
    }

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
