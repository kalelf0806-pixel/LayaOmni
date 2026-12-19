package com.bennoura.laya.core.db

import com.bennoura.laya.core.cognition.AndroidSqliteAccess
import com.bennoura.laya.core.cognition.ReadOnlySqliteHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class MedicalRecord(
    val rowId: Long,
    val nom: String,
    val nature: String,
    val cim10: String,
    val specialite: String,
    val fields: Map<String, String>
) {
    fun field(key: String): String = fields[key].orEmpty()

    fun clinicalText(): String = listOf(
        "Symptome", "Signe_clinique", "Motif_consultation", "Manifestation",
        "Signe_pathognomonique", "Signe_diagnostic_specifique", "Anamnese_maladie",
        "Localisation_anatomique", "Terrain", "Inspection", "Palpation",
        "Auscultation", "Percussion", "Temperature_T", "Complication_medical"
    ).mapNotNull { fields[it]?.takeIf { v -> v.isNotBlank() } }.joinToString(" | ")

    fun toDetailedMarkdown(): String = buildString {
        append("# $nom\n")
        if (nature.isNotBlank()) append("- **Nature** : $nature\n")
        if (cim10.isNotBlank()) append("- **CIM-10** : $cim10\n")
        if (specialite.isNotBlank()) append("- **Spécialité** : $specialite\n")
        append("\n")
        val sections = listOf(
            "Symptômes & Clinique" to listOf("Motif_consultation", "Symptome", "Signe_clinique", "Manifestation", "Signe_pathognomonique", "Anamnese_maladie", "Localisation_anatomique", "Terrain", "Antecedents_ATCD"),
            "Examen & Diagnostic" to listOf("Inspection", "Palpation", "Percussion", "Auscultation", "Signe_diagnostic_specifique", "Biologie", "Imagerie", "Electrophysiologie", "Diagnostic_Differentiel", "Etiologie_Cause"),
            "Évolution & Pronostic" to listOf("Delai_incubation", "Pronostic", "Complication_medical", "Risque_sante"),
            "Traitements & Soins" to listOf("Methode_traitement", "Medicament_utilise", "Substance_traitement", "Contrairement_Contre_indication", "Soins_Herboristerie_Brousse", "Effet_naturel_medicinal", "Point_acupuncture")
        )
        val used = mutableSetOf("Nom", "Nature_element", "ID_CIM10", "Specialite_medicale")
        for ((secTitle, keys) in sections) {
            val lines = keys.mapNotNull { k ->
                used += k
                fields[k]?.takeIf { it.isNotBlank() }?.let { "- **$k** : $it" }
            }
            if (lines.isNotEmpty()) {
                append("## $secTitle\n")
                lines.forEach { append(it).append('\n') }
                append('\n')
            }
        }
        val extra = fields.entries.filter { it.key !in used && it.value.isNotBlank() }
        if (extra.isNotEmpty()) {
            append("## Informations complémentaires\n")
            extra.forEach { (k, v) -> append("- **$k** : $v\n") }
        }
    }
}

class OfflineVaultReader {
    private val ftsStop = setOf("and", "or", "not", "near", "les", "des", "une", "pour", "avec", "sans", "dans", "par", "sur", "est", "sont", "qui", "que", "dit", "dis", "moi", "plus", "peux", "explique", "donne", "faire", "avoir", "etre", "tout", "quoi", "comment", "pourquoi", "encore", "detail")

    private val pathologyFilterSql = """
        (LOWER(COALESCE("Nature_element",'')) LIKE '%malad%'
         OR LOWER(COALESCE("Nature_element",'')) LIKE '%patholog%'
         OR LOWER(COALESCE("Nature_element",'')) LIKE '%syndrom%'
         OR LOWER(COALESCE("Nature_element",'')) LIKE '%trouble%')
        AND LOWER(COALESCE("Nature_element",'')) NOT LIKE '%plante%'
    """.trimIndent()

    private fun expandClinicalSynonyms(raw: String): String {
        val low = raw.lowercase()
        val extra = mutableListOf(raw)
        if ("mal de tete" in low || "mal de tête" in low || "maux de tete" in low) extra += "céphalée migraine"
        if ("mal au ventre" in low || "mal de ventre" in low) extra += "abdominal épigastrique nausée"
        if ("mal au dos" in low) extra += "lombaire rachis dorsalgie"
        if ("essoufflement" in low || "souffle court" in low) extra += "dyspnée respiratoire"
        if ("coeur" in low || "cœur" in low) extra += "cardiaque thoracique"
        if ("fievre" in low || "fièvre" in low) extra += "fébrile hyperthermie"
        if ("fatigue" in low) extra += "asthénie épuisement"
        return extra.joinToString(" ")
    }

    private fun toFtsTerm(tok: String): String {
        val variants = linkedSetOf(tok)
        if (tok == "cancer") variants += listOf("carcinome", "tumeur", "neoplasme", "néoplasme")
        if ("oe" in tok) variants += tok.replace("oe", "œ")
        if ("œ" in tok) variants += tok.replace("œ", "oe")
        val noAccent = java.text.Normalizer.normalize(tok, java.text.Normalizer.Form.NFD).replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        variants += noAccent
        if ("e" in noAccent) {
            variants += noAccent.replaceFirst("e", "é")
            variants += noAccent.replaceFirst("e", "è")
        }
        return if (variants.size == 1) "$tok*" else "(${variants.joinToString(" OR ") { "$it*" }})"
    }

    fun tokenizeFts(raw: String, minLen: Int = 3, maxTokens: Int = 8): List<String> =
        raw.trim().lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.length >= minLen && it !in ftsStop }
            .distinct()
            .take(maxTokens)

    suspend fun searchDiseasesByName(dbPath: String, query: String, limit: Int = 10): Result<List<MedicalRecord>> = withContext(Dispatchers.IO) {
        val file = File(dbPath)
        if (!file.exists() || !file.canRead()) return@withContext Result.failure(IllegalStateException("Base SQLite inaccessible : $dbPath"))
        val cleanQ = query.trim().lowercase()
        val tokens = tokenizeFts(cleanQ)
        if (tokens.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Requête trop courte (min 3 lettres)."))

        runCatching {
            AndroidSqliteAccess.open(file.absolutePath).use { database ->
                val table = findFtsTable(database) ?: error("Aucune table de recherche trouvée dans ${file.name}")
                val ftsAnd = tokens.joinToString(" AND ") { toFtsTerm(it) }
                val ftsOr = tokens.joinToString(" OR ") { toFtsTerm(it) }
                val nomAnd = "{ Nom } : ($ftsAnd)"
                val nomOr = "{ Nom } : ($ftsOr)"
                val out = linkedMapOf<Long, MedicalRecord>()

                val sqlNomPriority = """
                    SELECT rowid AS _rid, * FROM "$table"
                    WHERE "$table" MATCH ? AND $pathologyFilterSql
                    ORDER BY CASE WHEN LOWER(COALESCE("Nom",'')) = ? THEN 0 WHEN LOWER(COALESCE("Nom",'')) LIKE ? THEN 1 ELSE 2 END,
                             CASE WHEN COALESCE("Symptome",'') != '' THEN 0 ELSE 1 END,
                             LENGTH("Nom") ASC, bm25("$table") ASC
                    LIMIT ?
                """.trimIndent()

                for (expr in listOf(nomAnd, nomOr, ftsAnd, ftsOr)) {
                    if (out.size >= limit) break
                    runCatching {
                        database.query(sqlNomPriority, listOf(expr, cleanQ, "$cleanQ%", limit.toString()))
                            .forEach { collectRecord(it, out) }
                    }
                }

                if (out.isEmpty()) {
                    val sqlAny = """SELECT rowid AS _rid, * FROM "$table" WHERE "$table" MATCH ? ORDER BY bm25("$table") ASC LIMIT ?"""
                    runCatching {
                        database.query(sqlAny, listOf(ftsAnd, limit.toString())).forEach { collectRecord(it, out) }
                    }
                }
                if (out.isEmpty()) {
                    fallbackLikeSearch(database, table, tokens, limit, symptomsOnly = false).forEach { out.putIfAbsent(it.rowId, it) }
                }
                out.values.take(limit)
            }
        }
    }

    suspend fun searchBySymptoms(dbPath: String, symptomsQuery: String, limit: Int = 40): Result<List<MedicalRecord>> = withContext(Dispatchers.IO) {
        val file = File(dbPath)
        if (!file.exists() || !file.canRead()) return@withContext Result.failure(IllegalStateException("Base SQLite inaccessible : $dbPath"))
        val expandedQuery = expandClinicalSynonyms(symptomsQuery)
        val tokens = tokenizeFts(expandedQuery, minLen = 3, maxTokens = 10)
        if (tokens.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Décris au moins un symptôme (min 3 lettres)."))

        runCatching {
            AndroidSqliteAccess.open(file.absolutePath).use { database ->
                val table = findFtsTable(database) ?: error("Aucune table de recherche trouvée dans ${file.name}")
                val clinicalCols = "Symptome Signe_clinique Motif_consultation Manifestation Signe_pathognomonique Signe_diagnostic_specifique Anamnese_maladie Localisation_anatomique Terrain"
                val out = linkedMapOf<Long, MedicalRecord>()
                val colAnd = "{ $clinicalCols } : (${tokens.joinToString(" AND ") { toFtsTerm(it) }})"
                val colOr = "{ $clinicalCols } : (${tokens.joinToString(" OR ") { toFtsTerm(it) }})"
                val broadAnd = tokens.joinToString(" AND ") { toFtsTerm(it) }
                val broadOr = tokens.joinToString(" OR ") { toFtsTerm(it) }

                val sql = """
                    SELECT rowid AS _rid, * FROM "$table"
                    WHERE "$table" MATCH ?
                      AND $pathologyFilterSql
                      AND (COALESCE("Symptome",'') != '' OR COALESCE("Signe_clinique",'') != '' OR COALESCE("Motif_consultation",'') != '')
                    ORDER BY bm25("$table") ASC
                    LIMIT ?
                """.trimIndent()

                for (expr in listOf(colAnd, broadAnd, colOr, broadOr)) {
                    if (out.size >= limit) break
                    runCatching {
                        database.query(sql, listOf(expr, limit.toString())).forEach { collectRecord(it, out) }
                    }
                }
                if (out.isEmpty()) {
                    fallbackLikeSearch(database, table, tokens, limit, symptomsOnly = true).forEach { out.putIfAbsent(it.rowId, it) }
                }
                out.values.take(limit)
            }
        }
    }

    suspend fun searchDatabase(dbPath: String, userQuery: String, limit: Int = 4): Result<String> {
        val recs = searchDiseasesByName(dbPath, userQuery, limit).getOrElse { return Result.failure(it) }
        if (recs.isEmpty()) return Result.success("Aucun résultat dans ${File(dbPath).name}.")
        return Result.success(recs.joinToString("\\n\\n---\\n\\n") { it.toDetailedMarkdown() })
    }

    private fun findFtsTable(database: ReadOnlySqliteHandle): String? {
        val tables = database.query("SELECT name, sql FROM sqlite_master WHERE type='table'")
        return tables.firstOrNull {
            val name = it["name"]?.toString().orEmpty()
            val sql = it["sql"]?.toString().orEmpty()
            "fts" in name.lowercase() || "using fts5" in sql.lowercase()
        }?.get("name")?.toString()
            ?: tables.firstOrNull { !it["name"].toString().startsWith("sqlite_") }
                ?.get("name")?.toString()
    }

    private fun fallbackLikeSearch(
        database: ReadOnlySqliteHandle,
        table: String,
        tokens: List<String>,
        limit: Int,
        symptomsOnly: Boolean
    ): List<MedicalRecord> {
        val safeTable = table.replace("\"", "\"\"")
        val columns = database.query("PRAGMA table_info('$safeTable')")
            .mapNotNull { it["name"]?.toString() }
            .filter { it.isNotBlank() && it != "_rid" }
        if (columns.isEmpty()) return emptyList()
        val relevant = if (symptomsOnly) {
            columns.filter { it in setOf("Symptome", "Signe_clinique", "Motif_consultation", "Manifestation", "Signe_pathognomonique", "Anamnese_maladie", "Localisation_anatomique", "Terrain") }
                .ifEmpty { columns }
        } else {
            (listOf("Nom", "Nature_element", "ID_CIM10", "Specialite_medicale") + columns)
                .distinct().filter { it in columns }
        }
        val clauses = tokens.flatMap { _ ->
            relevant.map { "LOWER(COALESCE(CAST(\"$it\" AS TEXT),'')) LIKE ?" }
        }
        val where = clauses.joinToString(" OR ")
        val tokenPatterns = tokens.flatMap { token ->
            relevant.map { "%${token.lowercase()}%" }
        }
        val pathology = if ("Nature_element" in columns) " AND ($pathologyFilterSql)" else ""
        val sql = """
            SELECT rowid AS _rid, * FROM "$safeTable"
            WHERE ($where)$pathology
            ORDER BY CASE WHEN LOWER(COALESCE("Nom",'')) = ? THEN 0
                          WHEN LOWER(COALESCE("Nom",'')) LIKE ? THEN 1 ELSE 2 END,
                     LENGTH(COALESCE("Nom",'')) ASC
            LIMIT ?
        """.trimIndent()
        val parameters = tokenPatterns + listOf(tokens.first().lowercase(), "${tokens.first().lowercase()}%", limit.toString())
        return runCatching {
            database.query(sql, parameters).mapNotNull(::toMedicalRecord)
        }.getOrDefault(emptyList())
    }

    private fun collectRecord(row: Map<String, Any?>, out: MutableMap<Long, MedicalRecord>) {
        val record = toMedicalRecord(row) ?: return
        if (record.rowId !in out) out[record.rowId] = record
    }

    private fun toMedicalRecord(row: Map<String, Any?>): MedicalRecord? {
        val rowId = (row["_rid"] as? Number)?.toLong() ?: row["_rid"]?.toString()?.toLongOrNull() ?: return null
        val map = linkedMapOf<String, String>()
        row.forEach { (name, value) ->
            if (name == "_rid" || value == null) return@forEach
            val text = value.toString().trim()
            if (text.isNotBlank() && text.lowercase() !in setOf("none", "nan", "null", "n/a")) {
                map[name] = text.take(1800)
            }
        }
        if (map.isEmpty()) return null
        return MedicalRecord(
            rowId = rowId,
            nom = map["Nom"].orEmpty().ifBlank { "Fiche #$rowId" },
            nature = map["Nature_element"].orEmpty(),
            cim10 = map["ID_CIM10"].orEmpty(),
            specialite = map["Specialite_medicale"].orEmpty(),
            fields = map
        )
    }
}
