package com.bennoura.laya.cognition

import java.text.Normalizer
import java.util.Locale

/** Immutable snapshot of rows consumed by one lazy Lexique stream. */
public data class LexiqueV4ImportReport(
    public val dataLinesSeen: Long,
    public val importedRecords: Long,
    public val emptyLinesIgnored: Long,
    public val malformedLinesIgnored: Long
)

/**
 * Single-pass lazy import. The report is a snapshot and advances only as records are consumed.
 * No list of source lines or parsed records is retained by the importer.
 */
public class LexiqueV4ImportStream internal constructor(
    public val records: Sequence<LexicalEtymologyRecord>,
    private val reportProvider: () -> LexiqueV4ImportReport
) {
    public fun report(): LexiqueV4ImportReport = reportProvider()
}

/** Streaming TSV/CSV reader for Lexique v4-like exports. */
public class LexiqueV4StreamingImporter {
    public fun importLines(lines: Sequence<String>): LexiqueV4ImportStream {
        var seen = 0L
        var imported = 0L
        var empty = 0L
        var malformed = 0L
        var started = false
        val records = sequence {
            check(!started) { "A Lexique import stream can only be consumed once" }
            started = true
            val iterator = lines.iterator()
            if (!iterator.hasNext()) return@sequence
            val headerLine = iterator.next()
            val delimiter = detectDelimiter(headerLine)
            val headers = parseRow(headerLine, delimiter).map(::normalizeHeader)
            val formIndex = headers.indexOfFirst { it in FORM_HEADERS }
            val lemmaIndex = headers.indexOfFirst { it in LEMMA_HEADERS }
            val categoryIndex = headers.indexOfFirst { it in CATEGORY_HEADERS }
            require(formIndex >= 0 && lemmaIndex >= 0 && categoryIndex >= 0) {
                "Lexique header must explicitly contain form, lemma and part-of-speech columns"
            }
            val rootIndex = headers.indexOfFirst { it in ROOT_HEADERS }
            val rootTypeIndex = headers.indexOfFirst { it in ROOT_TYPE_HEADERS }
            val etymologyIndex = headers.indexOfFirst { it in ETYMOLOGY_HEADERS }
            val languageIndex = headers.indexOfFirst { it in LANGUAGE_HEADERS }
            while (iterator.hasNext()) {
                val line = iterator.next()
                if (line.isBlank()) {
                    empty++
                    continue
                }
                seen++
                val cells = runCatching { parseRow(line, delimiter) }.getOrNull()
                val form = cells?.getOrNull(formIndex)?.trim()
                val lemma = cells?.getOrNull(lemmaIndex)?.trim()
                val category = cells?.getOrNull(categoryIndex)?.trim()
                if (cells == null || form.isNullOrBlank() || lemma.isNullOrBlank() || category.isNullOrBlank() ||
                    cells.size <= maxOf(formIndex, lemmaIndex, categoryIndex)) {
                    malformed++
                    continue
                }
                val root = cells.getOrNull(rootIndex)?.trim()?.takeIf(String::isNotBlank)
                val etymology = cells.getOrNull(etymologyIndex)?.trim()?.takeIf(String::isNotBlank)
                val rootType = cells.getOrNull(rootTypeIndex)?.trim().orEmpty()
                val rootKind = rootKind(rootType, etymology)
                val language = cells.getOrNull(languageIndex)?.trim()?.takeIf(String::isNotBlank) ?: "fr"
                val projection = project(lemma) ?: project(form)
                val rootForm = root ?: extractRoot(etymology)
                val record = runCatching {
                    LexicalEtymologyRecord(
                        lemma = lemma,
                        language = language,
                        rootKind = rootKind,
                        rootForm = rootForm,
                        projection = projection,
                        surfaceForm = form,
                        partOfSpeech = category
                    )
                }.getOrNull()
                if (record == null) {
                    malformed++
                } else {
                    imported++
                    yield(record)
                }
            }
        }
        return LexiqueV4ImportStream(records) {
            LexiqueV4ImportReport(seen, imported, empty, malformed)
        }
    }

    private fun detectDelimiter(header: String): Char = when {
        '\t' in header -> '\t'
        ';' in header -> ';'
        else -> ','
    }

    private fun parseRow(line: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quoted = false
        var index = 0
        while (index < line.length) {
            val char = line[index]
            when {
                char == '"' && quoted && index + 1 < line.length && line[index + 1] == '"' -> {
                    current.append('"'); index++
                }
                char == '"' -> quoted = !quoted
                char == delimiter && !quoted -> {
                    result += current.toString(); current.setLength(0)
                }
                else -> current.append(char)
            }
            index++
        }
        require(!quoted) { "Unclosed quoted field" }
        result += current.toString()
        return result
    }

    private fun normalizeHeader(raw: String): String = normalize(raw).replace(' ', '_')

    private fun normalize(raw: String): String = Normalizer.normalize(raw.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }

    private fun rootKind(type: String, etymology: String?): LexicalRootKind {
        val explicitType = normalize(type)
        val origin = normalize(etymology.orEmpty())
        return when {
            "grec" in explicitType || "greek" in explicitType || "hellen" in explicitType ||
                (explicitType.isBlank() && ("grec" in origin || "greek" in origin || "hellen" in origin)) ->
                LexicalRootKind.ANCIENT_GREEK
            "latin" in explicitType || "latine" in explicitType ||
                (explicitType.isBlank() && ("latin" in origin || "latine" in origin)) ->
                LexicalRootKind.LATIN
            else -> LexicalRootKind.OTHER
        }
    }

    private fun extractRoot(etymology: String?): String? = etymology
        ?.substringAfterLast(':', etymology)
        ?.trim()
        ?.takeIf(String::isNotBlank)

    /** Applies the same closed primitive vocabulary used by the streaming importer. */
    public fun projectPrimitive(term: String): LexicalPrimitiveProjection? = project(term)

    private fun project(term: String): LexicalPrimitiveProjection? {
        val key = normalize(term).replace('-', ' ').replace('_', ' ')
            .replace("'", " ").replace("’", " ").replace(Regex("\\s+"), " ")
        val mapping = PROJECTIONS[key] ?: return null
        return LexicalPrimitiveProjection(mapping.first, mapping.second)
    }

    private companion object {
        val FORM_HEADERS = setOf("forme", "form", "surface_form", "ortho")
        val LEMMA_HEADERS = setOf("lemme", "lemma", "lexeme")
        val CATEGORY_HEADERS = setOf("categorie_grammaticale", "category", "pos", "part_of_speech", "cgram")
        val ROOT_HEADERS = setOf("racine", "root", "root_form", "radical")
        val ROOT_TYPE_HEADERS = setOf("type_racine", "root_type", "origine_type", "language_root")
        val ETYMOLOGY_HEADERS = setOf("etymologie", "etymology", "origine")
        val LANGUAGE_HEADERS = setOf("langue", "language", "lang")
        val PROJECTIONS: Map<String, Pair<LexicalPrimitiveKind, String>> = buildMap {
            fun spatial(vararg words: String, id: String) {
                words.forEach { put(it, LexicalPrimitiveKind.SPATIAL to id) }
            }
            fun math(vararg words: String, id: String) {
                words.forEach { put(it, LexicalPrimitiveKind.MATHEMATICAL to id) }
            }
            spatial("sur", "au dessus", "au dessus de", "superieur", "superieure", id = "ABOVE")
            spatial("sous", "en dessous", "en dessous de", "inferieur", "inferieure", id = "BELOW")
            spatial("a gauche", "a gauche de", "gauche", id = "LEFT_OF")
            spatial("a droite", "a droite de", "droite", id = "RIGHT_OF")
            spatial("devant", "en avant", id = "IN_FRONT_OF")
            spatial("derriere", "a l arriere", id = "BEHIND")
            spatial("dans", "a l interieur", "interieur", id = "INSIDE")
            spatial("a cote", "a cote de", id = "NEXT_TO")
            spatial("limite", "bord", "frontiere", id = "BOUNDARY_OF")
            spatial("extremite", "bout", id = "EXTREMITY_OF")
            math("maximum", "maximal", "maximale", "max", id = "MAX")
            math("minimum", "minimal", "minimale", "min", id = "MIN")
        }
    }
}
