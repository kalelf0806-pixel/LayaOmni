package com.bennoura.laya.cognition

/** Shared bounded CSV/TSV parsing primitives for external knowledge importers. */
internal object DelimitedTextParser {
    fun detectDelimiter(header: String): Char = when {
        '\t' in header -> '\t'
        ';' in header && ',' !in header -> ';'
        else -> ','
    }

    fun parseRow(line: String, delimiter: Char): List<String> {
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var afterClosingQuote = false
        var index = 0
        while (index < line.length) {
            val character = line[index]
            when {
                quoted && character == '"' && index + 1 < line.length && line[index + 1] == '"' -> {
                    field.append('"')
                    index++
                }
                quoted && character == '"' -> {
                    quoted = false
                    afterClosingQuote = true
                }
                quoted -> field.append(character)
                afterClosingQuote && character == delimiter -> {
                    fields += field.toString()
                    field.setLength(0)
                    afterClosingQuote = false
                }
                afterClosingQuote -> error("Unexpected character after a quoted delimited field")
                character == '"' -> {
                    require(field.isEmpty()) { "Quote must begin at the start of a delimited field" }
                    quoted = true
                }
                character == delimiter -> {
                    fields += field.toString()
                    field.setLength(0)
                }
                else -> field.append(character)
            }
            index++
        }
        require(!quoted) { "Unclosed quoted delimited field" }
        fields += field.toString()
        return fields
    }

    fun normalizeHeader(value: String): String =
        LexicalTokenPolicy.normalize(value.removePrefix("\uFEFF")).replace(' ', '_')
}
