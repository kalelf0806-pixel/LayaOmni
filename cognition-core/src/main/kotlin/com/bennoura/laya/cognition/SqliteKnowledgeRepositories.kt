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
        is Number -> value.toDouble()
        else -> value.toString().toDoubleOrNull()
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
    public constructor(connection: Connection, closeConnection: Boolean = false) :
        this(JdbcSqliteReadOnlyQueryPort(connection, closeConnection))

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
        public fun openReadOnly(path: Path): SqliteReadOnlyDatabase {
            val absolute = path.toAbsolutePath().normalize()
            require(absolute.toFile().isFile) { "SQLite database does not exist: " + absolute }
            val connection = DriverManager.getConnection("jdbc:sqlite:file:" + absolute + "?mode=ro")
            return try {
                SqliteReadOnlyDatabase(JdbcSqliteReadOnlyQueryPort(connection, closeConnection = true))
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
    private val closeConnection: Boolean = false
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
    public fun candidates(input: String): List<String> {
        val terms = tokenPattern.findAll(input).map { it.value }.distinct().toList()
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
)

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
                "familiarity", "auditory", "visual", "associations"),
            "fts_concepts" to setOf("mot", "associations")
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
        val matches = SafeFts5Query.candidates(query)
        if (matches.isEmpty()) return emptyList()
        for (match in matches) {
            val rows = database.query(
            """SELECT c.mot, c.concreteness, c.context_av, c.valence, c.arousal, c.sensory_exp,
               c.familiarity, c.auditory, c.visual, c.associations, f.associations AS matched_associations
               FROM fts_concepts f JOIN concepts c ON c.mot = f.mot
               WHERE fts_concepts MATCH ? ORDER BY c.mot LIMIT ?""",
            listOf(match, limit)
            )
            if (rows.isNotEmpty()) return rows.map { row ->
                LexiconSemanticSearchHit(
                    profile = row.toProfile(), matchedText = row.string("matched_associations").orEmpty()
                )
            }
        }
        return emptyList()
    }
}

public data class RomeSearchHit(
    public val entityType: String,
    public val referenceCode: String,
    public val title: String,
    public val content: String
)

private data class RomeLinkedItem(
    val referenceId: Long?,
    val label: String?,
    val description: String?,
    val path: String
)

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
            "arborescences" to setOf("type_arbo", "code", "libelle", "definition", "contenu_json"),
            "fts_rome" to setOf("type_entite", "code_ref", "titre", "contenu")
        ))
    }

    public fun occupationByCode(codeRome: String, importedAt: Instant): RomeImportedOccupation? {
        val code = codeRome.trim().uppercase(Locale.ROOT)
        if (!code.matches(Regex("[A-Z][0-9]{4,5}"))) return null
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

        val linked = parseLinkedItems(row.competenciesJson)
        val ids = linked.mapNotNull { it.referenceId }.distinct()
        val dbSkills = loadCompetencies(ids)
        val dbKnowledge = loadKnowledge(ids)
        val inlineSkills = linked.filter { it.label != null && isCompetencyPath(it.path) }.map {
            RomeCompetencyRow(
                it.referenceId ?: stableLong(it.label!!), it.label!!, null, null, null, it.description, null, null
            )
        }
        val skills = (dbSkills + inlineSkills).distinctBy { it.id }.sortedBy { it.id }

        val contexts = extractNamedValues(row.contextsJson, setOf("libelle", "label", "nom", "description", "contexte"))
        val sectors = extractNamedValues(row.sectorsJson, setOf("libelle", "label", "nom", "secteur"))
        val mobility = extractNamedValues(row.mobilityJson, setOf("libelle", "label", "nom", "mobilite"))
        val metadata = listOfNotNull(
            row.access?.takeIf(String::isNotBlank)?.let { "Accès au métier : " + it },
            row.eco?.takeIf(String::isNotBlank)?.let { "Transition écologique : " + it },
            row.digital?.takeIf(String::isNotBlank)?.let { "Transition numérique : " + it },
            row.demographic?.takeIf(String::isNotBlank)?.let { "Transition démographique : " + it },
            row.regulated?.takeIf(String::isNotBlank)?.let { "Emploi réglementé : " + it },
            row.executive?.takeIf(String::isNotBlank)?.let { "Emploi cadre : " + it },
            (dbKnowledge.map { it.label } + extractKnowledgeLabels(row.competenciesJson))
                .distinct().takeIf { it.isNotEmpty() }
                ?.let { "Savoirs associés : " + it.joinToString("; ") }
        )
        val conceptDefinition = listOf(
            row.definition.orEmpty(), metadata.joinToString("\n"),
            "Appellations : " + appellations.joinToString("; "),
            "Secteurs : " + sectors.joinToString("; "), "Mobilités : " + mobility.joinToString("; ")
        ).filter(String::isNotBlank).joinToString("\n")
        val conceptId = stableId("rome:v463:occupation:" + code)
        val labels = linkedMapOf("fr" to row.label)
        appellations.filter(String::isNotBlank).distinct().forEachIndexed { index, label ->
            labels["fr-x-rome-" + index] = label
        }
        val concept = CognitiveConcept(
            id = conceptId, labels = labels, definitions = mapOf("fr" to conceptDefinition),
            externalUris = mapOf("rome" to "urn:rome:v463:occupation:" + code)
        )

        val risks = extractNamedValues(row.contextsJson,
            setOf("risque", "risques", "danger", "dangers", "exposition", "contrainte", "securite"))
        val resources = extractNamedValues(row.competenciesJson,
            setOf("outil", "outils", "ressource", "ressources", "materiel", "equipement"))
        val competencies = skills.map { skill ->
            CognitiveCompetency(
                id = stableId("rome:v463:competency:" + code + ":" + skill.id),
                name = skill.label, domain = "ROME:" + code,
                description = skill.definition?.takeIf(String::isNotBlank) ?: skill.label,
                method = skill.definition?.takeIf(String::isNotBlank) ?: skill.label,
                preconditions = (contexts + listOfNotNull(skill.category, skill.subCategory)).distinct(),
                requiredResources = resources.distinct(), risks = risks.distinct(),
                validationTests = listOf(CompetencyValidationTest(
                    name = "Revue humaine de la compétence ROME",
                    description = "Vérifier la méthode, les préconditions, les ressources et les risques dans le contexte réel avant toute exécution.",
                    expectedResult = "Validation humaine explicite et vérification indépendante des contraintes de sûreté.",
                    outcome = CompetencyTestOutcome.NOT_RUN
                )),
                approvalStatus = CompetencyApprovalStatus.DRAFT, createdAt = importedAt,
                conceptIds = listOf(conceptId)
            )
        }
        return RomeImportedOccupation(code, concept, competencies)
    }

    public fun search(query: String, limit: Int = config.defaultSearchLimit): List<RomeSearchHit> {
        require(limit in 1..config.maximumSearchLimit)
        val matches = SafeFts5Query.candidates(query)
        if (matches.isEmpty()) return emptyList()
        for (match in matches) {
            val rows = database.query(
            """SELECT type_entite, code_ref, titre, contenu FROM fts_rome
               WHERE fts_rome MATCH ? ORDER BY type_entite, titre LIMIT ?""",
            listOf(match, limit)
            )
            if (rows.isNotEmpty()) return rows.map {
                RomeSearchHit(
                    entityType = requireNotNull(it.string("type_entite")),
                    referenceCode = requireNotNull(it.string("code_ref")),
                    title = requireNotNull(it.string("titre")),
                    content = it.string("contenu").orEmpty()
                )
            }
        }
        return emptyList()
    }

    private fun loadCompetencies(ids: List<Long>): List<RomeCompetencyRow> = loadRows(
        ids,
        """SELECT code_ogr, libelle, categorie, sous_categorie, nature, definition,
           transition_eco, transition_num FROM competences WHERE code_ogr IN (""",
        ") ORDER BY code_ogr"
    ) {
        RomeCompetencyRow(
            requireNotNull(long("code_ogr")), requireNotNull(string("libelle")), string("categorie"),
            string("sous_categorie"), string("nature"), string("definition"),
            string("transition_eco"), string("transition_num")
        )
    }

    private fun loadKnowledge(ids: List<Long>): List<RomeKnowledgeRow> = loadRows(
        ids, "SELECT code_ogr, libelle FROM savoirs WHERE code_ogr IN (", ") ORDER BY code_ogr"
    ) { RomeKnowledgeRow(requireNotNull(long("code_ogr")), requireNotNull(string("libelle"))) }

    private fun <T> loadRows(
        ids: List<Long>, prefix: String, suffix: String, read: SqliteRow.() -> T
    ): List<T> {
        if (ids.isEmpty()) return emptyList()
        return ids.distinct().sorted().chunked(config.inClauseChunkSize).flatMap { chunk ->
            val sql = prefix + chunk.joinToString(",") { "?" } + suffix
            database.query(sql, chunk).map { it.read() }
        }
    }

    private fun parseLinkedItems(raw: String?): List<RomeLinkedItem> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val result = mutableListOf<RomeLinkedItem>()
        fun walk(element: JsonElement, path: String) {
            when (element) {
                is JsonObject -> {
                    val keys = element.keys.associateBy { it.lowercase().replace('-', '_') }
                    val idKey = keys.entries.firstOrNull { it.key in setOf(
                        "code_ogr", "codeogr", "competence_id", "id_competence", "savoir_id", "id_savoir"
                    ) }?.value
                    val id = idKey?.let { element[it]?.jsonLongOrNull() }
                    val labelKey = keys.entries.firstNotNullOfOrNull { (key, original) ->
                        if (key in setOf("libelle", "label", "intitule", "nom")) original else null
                    }
                    val descriptionKey = keys.entries.firstNotNullOfOrNull { (key, original) ->
                        if (key in setOf("definition", "description", "detail")) original else null
                    }
                    val label = labelKey?.let { element[it]?.jsonText() }
                    val description = descriptionKey?.let { element[it]?.jsonText() }
                    if (id != null || label != null) result += RomeLinkedItem(id, label, description, path)
                    element.forEach { (key, value) -> walk(value, path + "/" + key.lowercase()) }
                }
                is JsonArray -> element.forEach { walk(it, path) }
                is JsonPrimitive -> if (path.contains("compet", ignoreCase = true) ||
                    path.contains("savoir", ignoreCase = true)) {
                    element.contentOrNull?.toLongOrNull()?.let {
                        result += RomeLinkedItem(it, null, null, path)
                    }
                }
            }
        }
        walk(root, "")
        return result.distinct()
    }

    private fun extractKnowledgeLabels(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val labels = linkedSetOf<String>()
        fun walk(element: JsonElement, path: String) {
            when (element) {
                is JsonObject -> {
                    val knowledgePath = path.split('/').any {
                        it.contains("savoir", ignoreCase = true) || it.contains("knowledge", ignoreCase = true)
                    }
                    if (knowledgePath) {
                        val label = element.entries.firstNotNullOfOrNull { (key, value) ->
                            if (key.lowercase() in setOf("libelle", "label", "intitule", "nom")) value.jsonText()
                            else null
                        }
                        label?.trim()?.takeIf(String::isNotBlank)?.let(labels::add)
                    }
                    element.forEach { (key, value) -> walk(value, path + "/" + key.lowercase()) }
                }
                is JsonArray -> element.forEach { walk(it, path) }
                else -> Unit
            }
        }
        walk(root, "")
        return labels.toList()
    }

    private fun extractNamedValues(raw: String?, acceptedKeys: Set<String>): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val values = linkedSetOf<String>()
        fun walk(element: JsonElement, key: String = "", selected: Boolean = false) {
            val selectedHere = selected || key in acceptedKeys
            when (element) {
                is JsonObject -> element.forEach { (childKey, child) ->
                    walk(child, childKey.lowercase(), selectedHere)
                }
                is JsonArray -> element.forEach { walk(it, key, selectedHere) }
                is JsonPrimitive -> if (selectedHere) element.contentOrNull?.trim()
                    ?.takeIf(String::isNotBlank)?.let(values::add)
            }
        }
        walk(root)
        return values.toList()
    }

    private fun isCompetencyPath(path: String): Boolean =
        "compet" in path || "savoir_faire" in path || "savoir-faire" in path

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
        val id: Long, val label: String, val category: String?, val subCategory: String?,
        val nature: String?, val definition: String?, val eco: String?, val digital: String?
    )
    private data class RomeKnowledgeRow(val id: Long, val label: String)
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
