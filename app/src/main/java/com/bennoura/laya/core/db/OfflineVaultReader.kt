package com.bennoura.laya.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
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
        val extra = fields.entries.filter { it.key !in used && it.value.isNotBlank() }.take(12)
        if (extra.isNotEmpty()) {
            append("## Informations complémentaires\n")
            extra.forEach { (k, v) -> append("- **$k** : $v\n") }
        }
    }
}

class OfflineVaultReader {
    private val driver = BundledSQLiteDriver()
    private val ftsStop = setOf("and", "or", "not", "near", "les", "des", "une", "pour", "avec", "sans", "dans", "par", "sur", "est", "sont", "qui", "que")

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

    fun tokenizeFts(raw: String, minLen: Int = 3, maxTokens: Int = 8): List<String> =
        raw.trim().lowercase()
            .replace(Regex("[^a-z0-9à-ÿ]+"), " ")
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
            driver.open(file.absolutePath, SQLITE_OPEN_READONLY).use { conn ->
                val table = findFtsTable(conn) ?: error("Aucune table FTS trouvée dans ${file.name}")
                val ftsAnd = tokens.joinToString(" AND ") { "$it*" }
                val ftsOr = tokens.joinToString(" OR ") { "$it*" }
                val out = linkedMapOf<Long, MedicalRecord>()

                val sqlExactPatho = """
                    SELECT rowid AS _rid, * FROM "$table"
                    WHERE "$table" MATCH ? AND $pathologyFilterSql AND LOWER(COALESCE("Nom",'')) LIKE ?
                    ORDER BY CASE WHEN LOWER("Nom") = ? THEN 0 WHEN LOWER("Nom") LIKE ? THEN 1 ELSE 2 END,
                             CASE WHEN COALESCE("Symptome",'') != '' THEN 0 ELSE 1 END,
                             LENGTH("Nom") ASC, bm25("$table") ASC
                    LIMIT ?
                """.trimIndent()
                runCatching {
                    conn.prepare(sqlExactPatho).use { st ->
                        st.bindText(1, ftsAnd); st.bindText(2, "%$cleanQ%"); st.bindText(3, cleanQ); st.bindText(4, "$cleanQ%"); st.bindLong(5, limit.toLong())
                        collectRecords(st, out)
                    }
                }

                if (out.size < limit) {
                    val sqlPatho = """
                        SELECT rowid AS _rid, * FROM "$table"
                        WHERE "$table" MATCH ? AND $pathologyFilterSql
                        ORDER BY CASE WHEN LOWER(COALESCE("Nom",'')) LIKE ? THEN 0 ELSE 1 END,
                                 CASE WHEN COALESCE("Symptome",'') != '' THEN 0 ELSE 1 END,
                                 bm25("$table") ASC
                        LIMIT ?
                    """.trimIndent()
                    for (expr in listOf(ftsAnd, ftsOr)) {
                        if (out.size >= limit) break
                        runCatching {
                            conn.prepare(sqlPatho).use { st ->
                                st.bindText(1, expr); st.bindText(2, "%$cleanQ%"); st.bindLong(3, limit.toLong())
                                collectRecords(st, out)
                            }
                        }
                    }
                }

                if (out.isEmpty()) {
                    val sqlAny = """SELECT rowid AS _rid, * FROM "$table" WHERE "$table" MATCH ? ORDER BY bm25("$table") ASC LIMIT ?"""
                    runCatching {
                        conn.prepare(sqlAny).use { st ->
                            st.bindText(1, ftsAnd); st.bindLong(2, limit.toLong())
                            collectRecords(st, out)
                        }
                    }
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
            driver.open(file.absolutePath, SQLITE_OPEN_READONLY).use { conn ->
                val table = findFtsTable(conn) ?: error("Aucune table FTS trouvée dans ${file.name}")
                val clinicalCols = "Symptome Signe_clinique Motif_consultation Manifestation Signe_pathognomonique Signe_diagnostic_specifique Anamnese_maladie Localisation_anatomique Terrain"
                val out = linkedMapOf<Long, MedicalRecord>()

                val colAnd = "{ $clinicalCols } : (${tokens.joinToString(" AND ") { "$it*" }})"
                val colOr = "{ $clinicalCols } : (${tokens.joinToString(" OR ") { "$it*" }})"
                val broadAnd = tokens.joinToString(" AND ") { "$it*" }
                val broadOr = tokens.joinToString(" OR ") { "$it*" }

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
                        conn.prepare(sql).use { st ->
                            st.bindText(1, expr)
                            st.bindLong(2, limit.toLong())
                            collectRecords(st, out)
                        }
                    }
                }
                out.values.take(limit)
            }
        }
    }

    suspend fun searchDatabase(dbPath: String, userQuery: String, limit: Int = 4): Result<String> {
        val recs = searchDiseasesByName(dbPath, userQuery, limit).getOrElse { return Result.failure(it) }
        if (recs.isEmpty()) return Result.success("Aucun résultat dans ${File(dbPath).name}.")
        return Result.success(recs.joinToString("\n\n---\n\n") { it.toDetailedMarkdown() })
    }

    private fun collectRecords(stmt: SQLiteStatement, out: MutableMap<Long, MedicalRecord>) {
        while (stmt.step()) {
            var rowId = -1L
            val map = linkedMapOf<String, String>()
            for (i in 0 until stmt.getColumnCount()) {
                val cName = stmt.getColumnName(i)
                if (cName == "_rid") {
                    if (!stmt.isNull(i)) rowId = stmt.getLong(i)
                    continue
                }
                if (!stmt.isNull(i)) {
                    val v = stmt.getText(i).trim()
                    if (v.isNotBlank() && v.lowercase() !in setOf("none", "nan", "null", "n/a")) {
                        map[cName] = v.take(1800)
                    }
                }
            }
            if (rowId >= 0 && rowId !in out && map.isNotEmpty()) {
                out[rowId] = MedicalRecord(
                    rowId = rowId,
                    nom = map["Nom"].orEmpty().ifBlank { "Fiche #$rowId" },
                    nature = map["Nature_element"].orEmpty(),
                    cim10 = map["ID_CIM10"].orEmpty(),
                    specialite = map["Specialite_medicale"].orEmpty(),
                    fields = map
                )
            }
        }
    }

    private fun findFtsTable(conn: SQLiteConnection): String? {
        val tables = mutableListOf<Pair<String, String>>()
        conn.prepare("SELECT name, sql FROM sqlite_master WHERE type='table'").use { stmt ->
            while (stmt.step()) tables += (if (!stmt.isNull(0)) stmt.getText(0) else "") to (if (!stmt.isNull(1)) stmt.getText(1) else "")
        }
        return tables.firstOrNull { "fts" in it.first.lowercase() || "fts" in it.second.lowercase() }?.first
            ?: tables.firstOrNull { !it.first.startsWith("sqlite_") }?.first
    }
}
