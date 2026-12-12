package com.bennoura.laya.cognition

import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A typed, immutable row returned by a platform SQLite query port. */
public data class SqliteRow(private val values: Map<String, Any?>) {
    public fun string(column: String): String? = values[column]?.toString()
    public fun long(column: String): Long? = when (val value = values[column]) {
        null -> null
        is Number -> value.toLong()
        else -> value.toString().toLongOrNull()
    }
    public fun double(column: String): Double? = when (val value = values[column]) {
        null -> null
        is Number -> value.toDouble().takeIf { it.isFinite() }
        else -> value.toString().toDoubleOrNull()?.takeIf { it.isFinite() }
    }
}

/**
 * Platform boundary for a SQLite connection opened in read-only mode.
 * Implementations must bind parameters, reject writes and close their underlying connection.
 */
public interface SqliteReadOnlyQueryPort : AutoCloseable {
    public fun query(sql: String, parameters: List<Any?> = emptyList()): List<SqliteRow>
}

/** Read-only database facade shared by JDBC hosts and Android's native SQLite adapter. */
public class SqliteReadOnlyDatabase(private val port: SqliteReadOnlyQueryPort) : AutoCloseable {
    public constructor(
        connection: Connection,
        closeConnection: Boolean = false,
        config: SqliteQueryPortConfig = SqliteQueryPortConfig()
    ) : this(JdbcSqliteReadOnlyQueryPort(connection, closeConnection, config))

    internal fun query(sql: String, parameters: List<Any?> = emptyList()): List<SqliteRow> =
        port.query(sql, parameters)

    internal fun queryOne(sql: String, parameters: List<Any?> = emptyList()): SqliteRow? =
        port.query(sql, parameters).firstOrNull()

    internal fun verifyTables(required: Map<String, Set<String>>) {
        required.forEach { (table, columns) ->
            val quoted = table.replace("'", "''")
            val actual = query("PRAGMA table_info('" + quoted + "')")
                .mapNotNull { it.string("name") }.toSet()
            require(actual.containsAll(columns)) {
                "SQLite table '" + table + "' is missing columns: " +
                    (columns - actual).sorted().joinToString()
            }
        }
    }

    override fun close() {
        port.close()
    }

    public companion object {
        /** Opens a filesystem database through SQLite JDBC using URI read-only mode. */
        public fun openReadOnly(
            path: Path,
            config: SqliteQueryPortConfig = SqliteQueryPortConfig()
        ): SqliteReadOnlyDatabase {
            val absolute = path.toAbsolutePath().normalize()
            require(absolute.toFile().isFile) { "SQLite database does not exist: " + absolute }
            val connection = DriverManager.getConnection("jdbc:sqlite:" + absolute.toUri().toASCIIString() + "?mode=ro")
            return try {
                SqliteReadOnlyDatabase(JdbcSqliteReadOnlyQueryPort(connection, closeConnection = true, config = config))
            } catch (failure: Throwable) {
                connection.close()
                throw failure
            }
        }
    }
}

/** JDBC implementation for JVM hosts; Android should use its native SQLiteQueryPort. */
public class JdbcSqliteReadOnlyQueryPort(
    private val connection: Connection,
    private val closeConnection: Boolean = false,
    private val config: SqliteQueryPortConfig = SqliteQueryPortConfig()
) : SqliteReadOnlyQueryPort {
    init {
        require(!connection.isClosed) { "SQLite connection is already closed" }
        connection.createStatement().use { it.execute("PRAGMA query_only = ON") }
        val enabled = connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA query_only").use { result -> result.next() && result.getInt(1) == 1 }
        }
        check(enabled) { "SQLite query_only mode could not be enabled" }
    }

    override fun query(sql: String, parameters: List<Any?>): List<SqliteRow> = synchronized(connection) {
        connection.prepareStatement(sql).use { statement ->
            parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeQuery().use { result ->
                val metadata = result.metaData
                val count = metadata.columnCount
                buildList {
                    while (result.next()) {
                        check(size < config.maximumRows) {
                            "SQLite query exceeded the configured row limit of " + config.maximumRows
                        }
                        val row = LinkedHashMap<String, Any?>(count)
                        for (index in 1..count) {
                            row[metadata.getColumnLabel(index)] = result.getObject(index)
                        }
                        add(SqliteRow(row))
                    }
                }
            }
        }
    }

    override fun close() {
        if (closeConnection && !connection.isClosed) connection.close()
    }
}

/** User text becomes quoted FTS5 terms; user-supplied operators and syntax are never executed. */
public object SafeFts5Query {
    private val tokenPattern = Regex("[\\p{L}\\p{N}_]+")
    public fun fromUserText(input: String): String = candidates(input).firstOrNull().orEmpty()

    /** Exact conjunction first, then a bounded OR fallback; all terms remain quoted literals. */
    public fun candidates(input: String, maximumTerms: Int = 32): List<String> {
        require(maximumTerms > 0)
        val terms = tokenPattern.findAll(input).map { it.value }.filter { LexicalTokenPolicy.shouldRetain(it) }
            .distinct().take(maximumTerms).toList()
        if (terms.isEmpty()) return emptyList()
        val quoted = terms.map { "\"" + it.replace("\"", "\"\"") + "\"" }
        val conjunction = quoted.joinToString(" AND ")
        val tolerant = quoted.joinToString(" OR ")
        return if (conjunction == tolerant) listOf(conjunction) else listOf(conjunction, tolerant)
    }
}

public data class LexiconMorphologyEntry(
    public val id: Long,
    public val surfaceForm: String,
    public val phonetic: String?,
    public val ipa: String?,
    public val lemma: String,
    public val grammaticalCategory: String,
    public val gender: String?,
    public val number: String?,
    public val wordFrequency: Double?,
    public val lemmaFrequency: Double?,
    public val isLemma: Boolean
) {
    init {
        require(id > 0L)
        require(surfaceForm.isNotBlank() && lemma.isNotBlank() && grammaticalCategory.isNotBlank())
        require(wordFrequency == null || wordFrequency.isFinite() && wordFrequency >= 0.0)
        require(lemmaFrequency == null || lemmaFrequency.isFinite() && lemmaFrequency >= 0.0)
    }

    public fun toEtymologyRecord(languageTag: String = "fr"): LexicalEtymologyRecord =
        LexicalEtymologyRecord(
            lemma = lemma, language = languageTag, rootKind = LexicalRootKind.OTHER,
            projection = LexicalPrimitiveVocabulary.project(lemma) ?: LexicalPrimitiveVocabulary.project(surfaceForm),
            surfaceForm = surfaceForm, partOfSpeech = grammaticalCategory
        )
}

public data class LexiconPsycholinguisticProfile(
    public val word: String,
    public val concreteness: Double?,
    public val contextAvailability: Double?,
    public val valence: Double?,
    public val arousal: Double?,
    public val sensoryExperience: Double?,
    public val familiarity: Double?,
    public val auditoryStrength: Double?,
    public val visualStrength: Double?,
    public val associations: List<String>
) {
    init {
        require(word.isNotBlank())
        require(listOf(
            concreteness, contextAvailability, valence, arousal, sensoryExperience,
            familiarity, auditoryStrength, visualStrength
        ).filterNotNull().all(Double::isFinite)) {
            "Psycholinguistic profile values must be finite when present"
        }
        require(associations.none(String::isBlank))
    }
}

public data class LexiconSemanticSearchHit(
    public val profile: LexiconPsycholinguisticProfile,
    public val matchedText: String
)

/** Read-only access to the indexed French Lexique and psycholinguistic tables. */
public class SqliteLexiconRepository(
    private val database: SqliteReadOnlyDatabase,
    private val config: LexiconRepositoryConfig = LexiconRepositoryConfig()
) {
    init {
        database.verifyTables(mapOf(
            "lexique" to setOf("id", "mot", "phono", "phono_ipa", "lemme", "cgram", "genre", "nombre",
                "freq_mot", "freq_lemme", "is_lem"),
            "concepts" to setOf("mot", "concreteness", "context_av", "valence", "arousal", "sensory_exp",
                "familiarity", "auditory", "visual", "associations")
        ))
    }

    /** Uses ordinary mot/lemme indexes for exact morphology lookups. */
    public fun searchMorphology(term: String, limit: Int = config.defaultMorphologyLimit): List<LexiconMorphologyEntry> {
        require(limit in 1..config.maximumQueryLimit)
        val normalized = term.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return emptyList()
        return database.query(
            """SELECT id, mot, phono, phono_ipa, lemme, cgram, genre, nombre,
               freq_mot, freq_lemme, is_lem FROM lexique
               WHERE mot = ? OR lemme = ?
               ORDER BY CASE WHEN mot = ? THEN 0 ELSE 1 END, id LIMIT ?""",
            listOf(normalized, normalized, normalized, limit)
        ).map { row ->
            LexiconMorphologyEntry(
                id = requireNotNull(row.long("id")), surfaceForm = requireNotNull(row.string("mot")),
                phonetic = row.string("phono"), ipa = row.string("phono_ipa"),
                lemma = requireNotNull(row.string("lemme")),
                grammaticalCategory = requireNotNull(row.string("cgram")),
                gender = row.string("genre"), number = row.string("nombre"),
                wordFrequency = row.double("freq_mot"), lemmaFrequency = row.double("freq_lemme"),
                isLemma = row.long("is_lem") == 1L
            )
        }
    }

    public fun searchLexicalRecords(term: String, limit: Int = config.defaultMorphologyLimit): List<LexicalEtymologyRecord> =
        searchMorphology(term, limit).map { it.toEtymologyRecord(config.languageTag) }

    public fun psycholinguisticProfile(word: String): LexiconPsycholinguisticProfile? {
        val normalized = word.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return null
        return database.queryOne(
            """SELECT mot, concreteness, context_av, valence, arousal, sensory_exp,
               familiarity, auditory, visual, associations FROM concepts WHERE mot = ?""",
            listOf(normalized)
        )?.toProfile()
    }

    /** Accent-insensitive FTS5 search over concept names and semantic association terms. */
    public fun searchSemanticAssociations(
        query: String,
        limit: Int = config.defaultMorphologyLimit
    ): List<LexiconSemanticSearchHit> {
        require(limit in 1..config.maximumQueryLimit)
        val matches = SafeFts5Query.candidates(query, config.maximumFtsTerms)
        if (matches.isEmpty()) return emptyList()
        for (match in matches) {
            val rows = runCatching {
                database.query(
                    """SELECT c.mot, c.concreteness, c.context_av, c.valence, c.arousal, c.sensory_exp,
                       c.familiarity, c.auditory, c.visual, c.associations, f.associations AS matched_associations
                       FROM fts_concepts f JOIN concepts c ON c.mot = f.mot
                       WHERE fts_concepts MATCH ? ORDER BY bm25(fts_concepts) ASC, c.mot LIMIT ?""",
                    listOf(match, limit)
                )
            }.getOrNull() ?: continue
            if (rows.isNotEmpty()) return rows.map { row ->
                LexiconSemanticSearchHit(
                    profile = row.toProfile(), matchedText = row.string("matched_associations").orEmpty()
                )
            }
        }

        val pattern = "%" + query.trim().lowercase(Locale.ROOT) + "%"
        if (pattern == "%%") return emptyList()
        return runCatching {
            database.query(
                """SELECT mot, concreteness, context_av, valence, arousal, sensory_exp,
                   familiarity, auditory, visual, associations, associations AS matched_associations
                   FROM concepts
                   WHERE LOWER(COALESCE(mot, '') || ' ' || COALESCE(associations, '')) LIKE ?
                   ORDER BY mot LIMIT ?""",
                listOf(pattern, limit)
            ).map { row ->
                LexiconSemanticSearchHit(
                    profile = row.toProfile(), matchedText = row.string("matched_associations").orEmpty()
                )
            }
        }.getOrDefault(emptyList())
    }
}

public data class RomeSearchHit(
    public val entityType: String,
    public val referenceCode: String,
    public val title: String,
    public val content: String
)

private data class RomeLinkedItem(val referenceId: Long?, val label: String?, val description: String?)

/** Read-only ROME v463 repository. Every hydrated competency is forcibly DRAFT/NOT_RUN. */
public class SqliteRomeRepository(
    private val database: SqliteReadOnlyDatabase,
    private val config: RomeRepositoryConfig = RomeRepositoryConfig()
) {
    init {
        database.verifyTables(mapOf(
            "metiers" to setOf("code_rome", "libelle", "definition", "acces_metier", "transition_eco",
                "transition_num", "transition_demo", "emploi_reglemente", "emploi_cadre", "competences_json",
                "contextes_json", "secteurs_json", "mobilites_json"),
            "appellations" to setOf("code_ogr", "code_rome", "libelle", "libelle_court", "transition_eco",
                "transition_num", "emploi_reglemente", "emploi_cadre", "peu_usite"),
            "competences" to setOf("code_ogr", "libelle", "categorie", "sous_categorie", "nature", "definition",
                "transition_eco", "transition_num"),
            "savoirs" to setOf("code_ogr", "libelle", "categorie", "sous_categorie", "nature",
                "transition_eco", "transition_num"),
            "contextes_travail" to setOf("code_ogr", "libelle", "type_contexte"),
            "arborescences" to setOf("type_arbo", "code", "libelle", "definition", "contenu_json")
        ))
    }

    public fun occupationByCode(codeRome: String, importedAt: Instant): RomeImportedOccupation? {
        val code = codeRome.trim().uppercase(Locale.ROOT)
        if (!config.occupationCodePattern.matches(code)) return null
        val row = database.queryOne(
            """SELECT code_rome, libelle, definition, acces_metier, transition_eco, transition_num,
               transition_demo, emploi_reglemente, emploi_cadre, competences_json, contextes_json,
               secteurs_json, mobilites_json FROM metiers WHERE code_rome = ?""",
            listOf(code)
        )?.let {
            OccupationRow(
                code = requireNotNull(it.string("code_rome")), label = requireNotNull(it.string("libelle")),
                definition = it.string("definition"), access = it.string("acces_metier"),
                eco = it.string("transition_eco"), digital = it.string("transition_num"),
                demographic = it.string("transition_demo"), regulated = it.string("emploi_reglemente"),
                executive = it.string("emploi_cadre"), competenciesJson = it.string("competences_json"),
                contextsJson = it.string("contextes_json"), sectorsJson = it.string("secteurs_json"),
                mobilityJson = it.string("mobilites_json")
            )
        } ?: return null

        val appellations = database.query(
            "SELECT libelle FROM appellations WHERE code_rome = ? ORDER BY code_ogr", listOf(code)
        ).mapNotNull { it.string("libelle") }

        // Parse each exported JSON column once and project all fields during one tree walk.
        val competencyJson = parseRomeJson(row.competenciesJson, RomeJsonColumn.COMPETENCIES)
        val contextJson = parseRomeJson(row.contextsJson, RomeJsonColumn.CONTEXTS)
        val sectorJson = parseRomeJson(row.sectorsJson, RomeJsonColumn.SECTORS)
        val mobilityJson = parseRomeJson(row.mobilityJson, RomeJsonColumn.MOBILITIES)
        val linked = competencyJson.linkedItems
        val ids = linked.mapNotNull { it.referenceId }.distinct()
        val dbSkills = loadCompetencies(ids)
        val dbKnowledge = loadKnowledge(competencyJson.knowledgeIds)
        val dbContexts = loadContexts(contextJson.contextIds)
        val inlineSkills = linked.filter { it.label != null }.map {
            RomeCompetencyRow(it.referenceId ?: stableLong(it.label!!), it.label!!, null, null, it.description)
        }
        val skills = (dbSkills + inlineSkills).distinctBy { it.id }.sortedBy { it.id }

        val contexts = (contextJson.contexts + dbContexts).distinct().sorted()
        val sectors = sectorJson.sectors
        val mobility = mobilityJson.mobilities
        val metadata = listOfNotNull(
            row.access?.takeIf(String::isNotBlank)?.let { "Accès au métier : " + it },
            row.eco?.takeIf(String::isNotBlank)?.let { "Transition écologique : " + it },
            row.digital?.takeIf(String::isNotBlank)?.let { "Transition numérique : " + it },
            row.demographic?.takeIf(String::isNotBlank)?.let { "Transition démographique : " + it },
            row.regulated?.takeIf(String::isNotBlank)?.let { "Emploi réglementé : " + it },
            row.executive?.takeIf(String::isNotBlank)?.let { "Emploi cadre : " + it },
            (dbKnowledge.map { it.label } + competencyJson.knowledge)
                .distinct().takeIf { it.isNotEmpty() }
                ?.let { config.knowledgeMetadataPrefix + " " + it.joinToString("; ") }
        )
        val conceptDefinition = listOf(
            row.definition.orEmpty(), metadata.joinToString("\n"),
            "Appellations : " + appellations.joinToString("; "),
            "Secteurs : " + sectors.joinToString("; "), "Mobilités : " + mobility.joinToString("; ")
        ).filter(String::isNotBlank).joinToString("\n")
        val conceptId = stableId("rome:" + config.taxonomyVersion + ":occupation:" + code)
        val labels = linkedMapOf(config.languageTag to row.label)
        appellations.filter(String::isNotBlank).distinct().forEachIndexed { index, label ->
            labels[config.languageTag + "-x-rome-" + index] = label
        }
        val concept = CognitiveConcept(
            id = conceptId, labels = labels, definitions = mapOf(config.languageTag to conceptDefinition),
            externalUris = mapOf("rome" to "urn:rome:" + config.taxonomyVersion + ":occupation:" + code)
        )

        val risks = contextJson.risks
        val resources = competencyJson.resources
        val competencies = skills.map { skill ->
            RomeDraftCompetencyFactory.create(
                id = stableId("rome:" + config.taxonomyVersion + ":competency:" + code + ":" + skill.id),
                name = skill.label,
                domain = "ROME:" + code,
                description = skill.definition?.takeIf(String::isNotBlank) ?: skill.label,
                method = skill.definition?.takeIf(String::isNotBlank) ?: skill.label,
                preconditions = contexts + listOfNotNull(skill.category, skill.subCategory),
                requiredResources = resources,
                risks = risks,
                createdAt = importedAt,
                conceptIds = listOf(conceptId)
            )
        }
        return RomeImportedOccupation(code, concept, competencies)
    }

    public fun search(query: String, limit: Int = config.defaultSearchLimit): List<RomeSearchHit> {
        require(limit in 1..config.maximumSearchLimit)
        val matches = SafeFts5Query.candidates(query, config.maximumFtsTerms)
        if (matches.isEmpty()) return emptyList()
        for (match in matches) {
            val rows = runCatching {
                database.query(
                    """SELECT type_entite, code_ref, titre, contenu FROM fts_rome
                       WHERE fts_rome MATCH ? ORDER BY bm25(fts_rome) ASC, type_entite, titre LIMIT ?""",
                    listOf(match, limit)
                )
            }.getOrNull() ?: continue
            if (rows.isNotEmpty()) return rows.map {
                RomeSearchHit(
                    entityType = requireNotNull(it.string("type_entite")),
                    referenceCode = requireNotNull(it.string("code_ref")),
                    title = requireNotNull(it.string("titre")),
                    content = it.string("contenu").orEmpty()
                )
            }
        }

        val pattern = "%" + query.trim().lowercase(Locale.ROOT) + "%"
        if (pattern == "%%") return emptyList()
        val fallbackSql = """SELECT entity_type, reference_code, title, content FROM (
            SELECT 'metier' AS entity_type, code_rome AS reference_code, libelle AS title,
                   COALESCE(definition, '') AS content
            FROM metiers
            WHERE LOWER(COALESCE(libelle, '') || ' ' || COALESCE(definition, '')) LIKE ?
            UNION ALL
            SELECT 'appellation', code_rome, libelle, COALESCE(libelle_court, '')
            FROM appellations
            WHERE LOWER(COALESCE(libelle, '') || ' ' || COALESCE(libelle_court, '')) LIKE ?
            UNION ALL
            SELECT 'competence', CAST(code_ogr AS TEXT), libelle, COALESCE(definition, '')
            FROM competences
            WHERE LOWER(COALESCE(libelle, '') || ' ' || COALESCE(definition, '')) LIKE ?
            UNION ALL
            SELECT 'savoir', CAST(code_ogr AS TEXT), libelle, COALESCE(categorie, '')
            FROM savoirs
            WHERE LOWER(COALESCE(libelle, '') || ' ' || COALESCE(categorie, '') || ' ' ||
                         COALESCE(sous_categorie, '') || ' ' || COALESCE(nature, '')) LIKE ?
        ) ORDER BY entity_type, title LIMIT ?"""
        return runCatching {
            database.query(fallbackSql, listOf(pattern, pattern, pattern, pattern, limit)).map {
                RomeSearchHit(
                    entityType = requireNotNull(it.string("entity_type")),
                    referenceCode = requireNotNull(it.string("reference_code")),
                    title = requireNotNull(it.string("title")),
                    content = it.string("content").orEmpty()
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun loadCompetencies(ids: List<Long>): List<RomeCompetencyRow> = loadRows(
        ids,
        """SELECT code_ogr, libelle, categorie, sous_categorie, nature, definition,
           transition_eco, transition_num FROM competences WHERE code_ogr IN (""",
        ") ORDER BY code_ogr"
    ) {
        RomeCompetencyRow(
            requireNotNull(long("code_ogr")), requireNotNull(string("libelle")),
            string("categorie"), string("sous_categorie"), string("definition")
        )
    }

    private fun loadContexts(ids: List<Long>): List<String> = loadRows(
        ids,
        "SELECT code_ogr, libelle, type_contexte FROM contextes_travail WHERE code_ogr IN (",
        ") ORDER BY code_ogr"
    ) {
        listOfNotNull(string("libelle"), string("type_contexte")).distinct()
    }.flatten().distinct()

    private fun loadKnowledge(ids: List<Long>): List<RomeKnowledgeRow> = loadRows(
        ids, "SELECT code_ogr, libelle FROM savoirs WHERE code_ogr IN (", ") ORDER BY code_ogr"
    ) { RomeKnowledgeRow(requireNotNull(string("libelle"))) }

    private fun <T> loadRows(
        ids: List<Long>, prefix: String, suffix: String, read: SqliteRow.() -> T
    ): List<T> {
        if (ids.isEmpty()) return emptyList()
        return ids.distinct().sorted().chunked(config.inClauseChunkSize).flatMap { chunk ->
            val sql = prefix + chunk.joinToString(",") { "?" } + suffix
            database.query(sql, chunk).map { it.read() }
        }
    }

    private enum class RomeJsonColumn { COMPETENCIES, CONTEXTS, SECTORS, MOBILITIES }

    private data class RomeJsonProjection(
        val linkedItems: List<RomeLinkedItem> = emptyList(),
        val knowledgeIds: List<Long> = emptyList(),
        val contextIds: List<Long> = emptyList(),
        val knowledge: List<String> = emptyList(),
        val resources: List<String> = emptyList(),
        val contexts: List<String> = emptyList(),
        val sectors: List<String> = emptyList(),
        val mobilities: List<String> = emptyList(),
        val risks: List<String> = emptyList()
    )

    private fun parseRomeJson(raw: String?, column: RomeJsonColumn): RomeJsonProjection {
        if (raw.isNullOrBlank()) return RomeJsonProjection()
        require(raw.length <= config.maximumJsonCharacters) {
            "ROME " + column.name.lowercase(Locale.ROOT) +
                " JSON exceeds the configured character limit of " + config.maximumJsonCharacters
        }
        val root = try {
            Json.parseToJsonElement(raw)
        } catch (failure: RuntimeException) {
            throw IllegalArgumentException("Invalid ROME " + column.name.lowercase(Locale.ROOT) + " JSON", failure)
        }
        val linked = linkedSetOf<RomeLinkedItem>()
        val knowledgeIds = linkedSetOf<Long>()
        val contextIds = linkedSetOf<Long>()
        val knowledge = linkedSetOf<String>()
        val resources = linkedSetOf<String>()
        val contexts = linkedSetOf<String>()
        val sectors = linkedSetOf<String>()
        val mobilities = linkedSetOf<String>()
        val risks = linkedSetOf<String>()
        fun addValue(target: String, value: String) {
            val clean = value.trim().takeIf(String::isNotBlank) ?: return
            when (target) {
                "resource" -> resources += clean
                "knowledge" -> knowledge += clean
                "context" -> contexts += clean
                "sector" -> sectors += clean
                "mobility" -> mobilities += clean
                "risk" -> risks += clean
            }
        }

        fun walk(element: JsonElement, path: String) {
            val normalizedPath = LexicalTokenPolicy.normalize(path).replace(' ', '_')
            val target = jsonCategory(column, normalizedPath)
            when (element) {
                is JsonObject -> {
                    val normalizedKeys = element.keys.associateBy {
                        LexicalTokenPolicy.normalize(it).replace(' ', '_')
                    }
                    val id = JSON_ID_KEYS.firstNotNullOfOrNull { key ->
                        normalizedKeys[key]?.let { element[it]?.jsonLongOrNull() }
                    }
                    val label = JSON_LABEL_PRIORITY.firstNotNullOfOrNull { key ->
                            normalizedKeys[key]?.let { element[it]?.jsonText() }
                        }
                    val description = JSON_DESCRIPTION_PRIORITY.firstNotNullOfOrNull { key ->
                            normalizedKeys[key]?.let { element[it]?.jsonText() }
                        }
                    if (target == "competency" && (id != null || label != null)) {
                        linked += RomeLinkedItem(id, label, description)
                    } else if (target == "knowledge") {
                        id?.let(knowledgeIds::add)
                        if (label != null) addValue(target, label)
                    } else if (target == "context") {
                        id?.let(contextIds::add)
                        if (label != null) addValue(target, label)
                    } else if (label != null) {
                        addValue(target, label)
                    }
                    element.forEach { (key, value) ->
                        val normalizedKey = LexicalTokenPolicy.normalize(key).replace(' ', '_')
                        if (normalizedKey !in JSON_LABEL_KEYS && normalizedKey !in JSON_ID_KEYS) {
                            walk(value, path + "/" + key.lowercase())
                        }
                    }
                }
                is JsonArray -> element.forEach { walk(it, path) }
                is JsonPrimitive -> {
                    if (element.isString) addValue(target, element.content)
                    else if (target == "competency") {
                        element.contentOrNull?.toLongOrNull()?.let { linked += RomeLinkedItem(it, null, null) }
                    } else if (target == "knowledge") {
                        element.contentOrNull?.toLongOrNull()?.let(knowledgeIds::add)
                    } else if (target == "context") {
                        element.contentOrNull?.toLongOrNull()?.let(contextIds::add)
                    }
                }
            }
        }

        walk(root, "")
        return RomeJsonProjection(
            linkedItems = linked.toList(),
            knowledgeIds = knowledgeIds.toList(),
            contextIds = contextIds.toList(),
            knowledge = knowledge.toList(),
            resources = resources.toList(),
            contexts = contexts.toList(),
            sectors = sectors.toList(),
            mobilities = mobilities.toList(),
            risks = risks.toList()
        )
    }

    private fun jsonCategory(column: RomeJsonColumn, path: String): String = when (column) {
        RomeJsonColumn.COMPETENCIES -> when {
            path.contains("ressource") || path.contains("outil") ||
                path.contains("materiel") || path.contains("equipement") -> "resource"
            path.contains("savoir") && !path.contains("savoir_faire") -> "knowledge"
            path.contains("compet") || path.contains("savoir_faire") -> "competency"
            else -> "other"
        }
        RomeJsonColumn.CONTEXTS -> if (RISK_PATH_SEGMENTS.any(path::contains)) "risk" else "context"
        RomeJsonColumn.SECTORS -> "sector"
        RomeJsonColumn.MOBILITIES -> "mobility"
    }

    private companion object {
        val JSON_LABEL_KEYS: Set<String> = setOf(
            "libelle", "label", "intitule", "nom", "description", "texte", "detail"
        )
        val JSON_LABEL_PRIORITY: List<String> =
            listOf("libelle", "label", "intitule", "nom", "texte", "description", "detail")
        val JSON_DESCRIPTION_PRIORITY: List<String> = listOf("definition", "description", "detail")
        val JSON_ID_KEYS: Set<String> = setOf(
            "code_ogr", "codeogr", "competence_id", "id_competence", "savoir_id", "id_savoir",
            "context_id", "id_context", "contexte_id", "id_contexte"
        )
        val RISK_PATH_SEGMENTS: List<String> =
            listOf("risque", "danger", "exposition", "contrainte", "securite")
    }

    private fun stableLong(value: String): Long =
        UUID.nameUUIDFromBytes(value.toByteArray(StandardCharsets.UTF_8)).mostSignificantBits and Long.MAX_VALUE

    private fun stableId(value: String): CognitiveId =
        CognitiveId.parse(UUID.nameUUIDFromBytes(value.toByteArray(StandardCharsets.UTF_8)).toString())

    private data class OccupationRow(
        val code: String, val label: String, val definition: String?, val access: String?,
        val eco: String?, val digital: String?, val demographic: String?, val regulated: String?,
        val executive: String?, val competenciesJson: String?, val contextsJson: String?,
        val sectorsJson: String?, val mobilityJson: String?
    )
    private data class RomeCompetencyRow(
        val id: Long, val label: String, val category: String?, val subCategory: String?, val definition: String?
    )
    private data class RomeKnowledgeRow(val label: String)
}

private fun JsonElement.jsonText(): String? =
    (this as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
private fun JsonElement.jsonLongOrNull(): Long? =
    (this as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
private fun SqliteRow.toProfile(): LexiconPsycholinguisticProfile {
    val raw = string("associations")
    return LexiconPsycholinguisticProfile(
        word = requireNotNull(string("mot")), concreteness = double("concreteness"),
        contextAvailability = double("context_av"), valence = double("valence"),
        arousal = double("arousal"), sensoryExperience = double("sensory_exp"),
        familiarity = double("familiarity"), auditoryStrength = double("auditory"),
        visualStrength = double("visual"),
        associations = raw?.split('|')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
    )
}
