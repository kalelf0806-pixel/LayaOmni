package com.bennoura.laya.cognition

/** Shared bounded CSV/TSV parsing primitives for external knowledge importers. */
internal object DelimitedTextParser {
    fun detectDelimiter(header: String): Char {
        val counts = linkedMapOf(',' to 0, ';' to 0, '\t' to 0)
        var quoted = false
        var index = 0
        while (index < header.length) {
            val character = header[index]
            when {
                character == '"' && quoted && index + 1 < header.length && header[index + 1] == '"' -> index++
                character == '"' -> quoted = !quoted
                !quoted && character in counts -> counts[character] = counts.getValue(character) + 1
            }
            index++
        }
        return counts.entries.maxWithOrNull(
            compareBy<Map.Entry<Char, Int>> { it.value }
                .thenBy { when (it.key) { '\t' -> 3; ';' -> 2; else -> 1 } }
        )?.takeIf { it.value > 0 }?.key ?: ','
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
