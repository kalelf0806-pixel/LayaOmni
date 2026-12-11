package com.bennoura.laya.cognition

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private data class RomeSkill(
    val name: String,
    val description: String,
    val method: String
)

/** One imported ROME occupation and its strictly non-executable competency drafts. */
public data class RomeImportedOccupation(
    public val romeCode: String,
    public val concept: CognitiveConcept,
    public val competencies: List<CognitiveCompetency>
)

/** Deterministic accounting for accepted and skipped occupation rows. */
public data class RomeImportReport(
    public val recordsSeen: Int,
    public val occupationsImported: Int,
    public val malformedRecords: Int
)

/** Single-pass lazy stream for large delimited ROME exports. */
public class RomeImportStream internal constructor(
    public val records: Sequence<RomeImportedOccupation>,
    private val reportProvider: () -> RomeImportReport
) {
    public fun report(): RomeImportReport = reportProvider()
}

/** Materialized domain output; source files themselves are never copied into the repository. */
public data class RomeImportResult(
    public val occupations: List<RomeImportedOccupation>,
    public val report: RomeImportReport
)

/**
 * Imports structured ROME exports as terminology and unapproved descriptive competencies.
 *
 * Every imported competency is forcibly DRAFT and starts with a NOT_RUN validation test.
 * Importing knowledge never grants execution authority.
 */
public class RomeCompetencyImporter(
    private val config: RomeImportConfig = RomeImportConfig()
) {
    public constructor(occupationBaseUri: String) : this(RomeImportConfig(occupationBaseUri))

    public fun importJson(json: String, importedAt: Instant): RomeImportResult {
        require(json.length <= config.maximumJsonCharacters) {
            "ROME JSON export exceeds the configured character limit of " + config.maximumJsonCharacters
        }
        val root = try {
            Json.parseToJsonElement(json)
        } catch (failure: RuntimeException) {
            throw IllegalArgumentException("Invalid ROME JSON export", failure)
        }
        val rows = when (root) {
            is JsonArray -> root
            is JsonObject -> sequenceOf("metiers", "occupations", "items", "records")
                .firstNotNullOfOrNull { key -> root[key] as? JsonArray }
                ?: throw IllegalArgumentException("ROME JSON must contain an occupation array")
            else -> throw IllegalArgumentException("ROME JSON root must be an array or object")
        }
        var malformed = 0
        val imported = rows.mapNotNull { element ->
            val parsed = runCatching { parseJsonOccupation(element, importedAt) }.getOrNull()
            if (parsed == null) malformed++
            parsed
        }.sortedBy { it.romeCode }
        return RomeImportResult(
            occupations = imported,
            report = RomeImportReport(rows.size, imported.size, malformed)
        )
    }

    /** Reads a header-first CSV/TSV sequence. The delimiter is explicit or inferred from the header. */
    public fun importDelimited(
        lines: Sequence<String>,
        importedAt: Instant,
        delimiter: Char? = null
    ): RomeImportResult {
        val stream = streamDelimited(lines, importedAt, delimiter)
        val occupations = stream.records.toList().sortedBy { it.romeCode }
        return RomeImportResult(occupations, stream.report())
    }

    /** Lazy single-pass CSV/TSV import; each occupation is emitted before the next row is parsed. */
    public fun streamDelimited(
        lines: Sequence<String>,
        importedAt: Instant,
        delimiter: Char? = null
    ): RomeImportStream {
        var seen = 0
        var imported = 0
        var malformed = 0
        var started = false
        val records = sequence {
            check(!started) { "A ROME import stream can only be consumed once" }
            started = true
            val iterator = lines.iterator()
            if (!iterator.hasNext()) return@sequence
            val headerLine = iterator.next()
            require(headerLine.length <= config.maximumLineLength) {
                "ROME header exceeds the configured maximum line length"
            }
            val separator = delimiter ?: when {
                '\t' in headerLine -> '\t'
                ';' in headerLine && ',' !in headerLine -> ';'
                else -> ','
            }
            val headers = parseDelimitedRow(headerLine, separator).map(::normalizeHeader)
            require("code_rome" in headers && ("intitule" in headers || "titre" in headers)) {
                "ROME export header requires code_rome and intitule"
            }
            while (iterator.hasNext()) {
                val line = iterator.next()
                if (line.isBlank()) continue
                seen++
                if (line.length > config.maximumLineLength) {
                    malformed++
                    continue
                }
                val cells = runCatching { parseDelimitedRow(line, separator) }.getOrNull()
                val values = cells?.let { headers.indices.associate { index ->
                    headers[index] to it.getOrElse(index) { "" }
                } }
                val occupation = values?.let { runCatching {
                    parseDelimitedOccupation(it, importedAt)
                }.getOrNull() }
                if (occupation == null) {
                    malformed++
                } else {
                    imported++
                    yield(occupation)
                }
            }
        }
        return RomeImportStream(records) {
            RomeImportReport(seen, imported, malformed)
        }
    }

    private fun parseJsonOccupation(element: JsonElement, importedAt: Instant): RomeImportedOccupation {
        val row = element as? JsonObject ?: error("ROME occupation must be an object")
        val code = row.string("code_rome", "codeRome", "code")
            ?: error("ROME code is missing")
        val title = row.string("intitule", "intitulé", "titre", "title")
            ?: error("ROME title is missing")
        val definition = row.string("definition", "définition", "description")
            ?: error("ROME definition is missing")
        val skills = row.skills("savoir_faire", "savoirFaire", "savoir-faire", "skills", "competences")
        val knowledge = row.strings("savoirs", "savoir", "knowledge")
        val tools = row.strings("outils", "ressources", "tools", "resources")
        val contexts = row.strings("contextes", "environnements", "contexts")
        val risks = row.strings("risques", "risks")
        return createOccupation(code, title, definition, skills, knowledge, tools, contexts, risks, importedAt)
    }

    private fun parseDelimitedOccupation(values: Map<String, String>, importedAt: Instant): RomeImportedOccupation {
        fun get(vararg names: String): String? = names.firstNotNullOfOrNull { values[normalizeHeader(it)]?.takeIf(String::isNotBlank) }
        val code = get("code_rome", "code")
            ?: error("ROME code missing")
        val title = get("intitule", "titre", "title")
            ?: error("ROME title missing")
        val definition = get("definition", "description")
            ?: error("ROME definition missing")
        fun split(vararg names: String): List<String> = get(*names)
            ?.split("||", "|")
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty()
        return createOccupation(
            code, title, definition,
            split("savoir_faire", "skills").map { RomeSkill(it, it, it) },
            split("savoirs", "knowledge"),
            split("outils", "ressources", "tools"),
            split("contextes", "contexts"),
            split("risques", "risks"),
            importedAt
        )
    }

    private fun createOccupation(
        rawCode: String,
        title: String,
        definition: String,
        skills: List<RomeSkill>,
        knowledge: List<String>,
        tools: List<String>,
        contexts: List<String>,
        risks: List<String>,
        importedAt: Instant
    ): RomeImportedOccupation {
        val code = rawCode.trim().uppercase(Locale.ROOT)
        require(config.occupationCodePattern.matches(code)) { "Invalid ROME code: $rawCode" }
        require(title.isNotBlank() && definition.isNotBlank()) { "ROME title and definition are required" }
        val uri = config.occupationBaseUri.trimEnd('/') + "/" +
            URLEncoder.encode(code, StandardCharsets.UTF_8).replace("+", "%20")
        val conceptId = stableId("rome:occupation:$code")
        val concept = CognitiveConcept(
            id = conceptId,
            labels = mapOf("fr" to title.trim()),
            definitions = mapOf("fr" to definition.trim()),
            externalUris = mapOf("rome" to uri)
        )
        val distinctSkills = skills.filter { it.name.isNotBlank() }
            .distinctBy { it.name }
            .sortedBy { it.name }
        val competencies = distinctSkills.map { skill ->
            val id = stableId("rome:competency:$code:${skill.name}")
            CognitiveCompetency(
                id = id,
                name = skill.name,
                domain = "ROME:$code",
                description = skill.description,
                method = skill.method,
                preconditions = contexts,
                requiredResources = tools,
                risks = risks,
                validationTests = listOf(
                    CompetencyValidationTest(
                        name = "Validation humaine et sécurité",
                        description = "Évaluer la méthode, les préconditions, les ressources et les risques avant toute mise en pratique.",
                        expectedResult = "Validation explicite, contextualisée et conforme au noyau de sûreté.",
                        outcome = CompetencyTestOutcome.NOT_RUN
                    )
                ),
                conceptIds = listOf(conceptId),
                approvalStatus = CompetencyApprovalStatus.DRAFT,
                createdAt = importedAt
            )
        }
        // Theoretical knowledge is retained as descriptive context, not converted into executable steps.
        val enrichedConcept = if (knowledge.isEmpty()) concept else concept.copy(
            definitions = mapOf("fr" to (definition.trim() + "\nSavoirs associés : " + knowledge.joinToString("; ")))
        )
        return RomeImportedOccupation(code, enrichedConcept, competencies)
    }

    private fun JsonObject.string(vararg names: String): String? =
        names.firstNotNullOfOrNull { key -> this[key]?.let { value ->
            when (value) {
                is JsonPrimitive -> value.contentOrNull?.takeIf(String::isNotBlank)
                else -> null
            }
        } }

    private fun JsonObject.skills(vararg names: String): List<RomeSkill> {
        val element = names.firstNotNullOfOrNull { this[it] } ?: return emptyList()
        return when (element) {
            is JsonPrimitive -> element.contentOrNull?.split("||", "|", "\\n")
                ?.map(String::trim)?.filter(String::isNotEmpty)
                ?.map { RomeSkill(it, it, it) }.orEmpty()
            is JsonArray -> element.mapNotNull { item ->
                when (item) {
                    is JsonPrimitive -> item.contentOrNull?.takeIf(String::isNotBlank)
                        ?.let { RomeSkill(it, it, it) }
                    is JsonObject -> {
                        val name = item.string("intitule", "intitulé", "nom", "libelle", "libellé", "label", "name", "titre")
                        val description = item.string("description", "definition", "définition", "detail") ?: name
                        val method = item.string("methode", "method", "mise_en_oeuvre", "modalites") ?: description
                        if (name == null || description == null || method == null) null
                        else RomeSkill(name, description, method)
                    }
                    else -> null
                }
            }
            else -> emptyList()
        }
    }

    private fun JsonObject.strings(vararg names: String): List<String> {
        val element = names.firstNotNullOfOrNull { this[it] } ?: return emptyList()
        return when (element) {
            is JsonPrimitive -> element.contentOrNull?.split("||", "|", "\n")
                ?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
            is JsonArray -> element.mapNotNull { item ->
                when (item) {
                    is JsonPrimitive -> item.contentOrNull?.takeIf(String::isNotBlank)
                    is JsonObject -> item.string("intitule", "intitulé", "nom", "libelle", "libellé", "label", "name", "description", "texte")
                    else -> null
                }
            }
            else -> emptyList()
        }
    }

    private fun parseDelimitedRow(line: String, delimiter: Char): List<String> {
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var index = 0
        while (index < line.length) {
            val char = line[index]
            when {
                char == '"' && quoted && index + 1 < line.length && line[index + 1] == '"' -> {
                    field.append('"'); index++
                }
                char == '"' -> quoted = !quoted
                char == delimiter && !quoted -> {
                    fields += field.toString(); field.setLength(0)
                }
                else -> field.append(char)
            }
            index++
        }
        require(!quoted) { "Unclosed quoted CSV field" }
        fields += field.toString()
        return fields
    }

    private fun normalizeHeader(value: String): String = value.trim().lowercase(Locale.ROOT)
        .replace('é', 'e').replace('è', 'e').replace('ê', 'e')
        .replace('à', 'a').replace(' ', '_').replace('-', '_')

    private fun stableId(value: String): CognitiveId =
        CognitiveId.parse(UUID.nameUUIDFromBytes(value.toByteArray(StandardCharsets.UTF_8)).toString())
}
