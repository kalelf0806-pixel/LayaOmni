package com.bennoura.laya.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class OfflineVaultReader {
    private val driver = BundledSQLiteDriver()

    suspend fun searchDatabase(dbPath: String, userQuery: String, limit: Int = 4): Result<String> = withContext(Dispatchers.IO) {
        val file = File(dbPath)
        if (!file.exists() || !file.canRead()) {
            return@withContext Result.failure(IllegalStateException("Base SQLite inaccessible : $dbPath"))
        }
        val cleanQ = userQuery.trim().lowercase()
        val tokens = cleanQ.replace(Regex("[^a-z0-9à-ÿ]+"), " ")
            .trim().split(Regex("\\s+")).filter { it.length >= 3 }.take(6)
        if (tokens.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Requête trop courte (min 3 lettres)."))

        runCatching {
            driver.open(file.absolutePath, SQLITE_OPEN_READONLY).use { conn ->
                val tableName = findFtsTable(conn) ?: error("Aucune table FTS trouvée dans ${file.name}")
                val cols = getTableColumns(conn, tableName)
                val nomCol = cols.firstOrNull { it.equals("Nom", ignoreCase = true) || it.equals("title", ignoreCase = true) }
                val ftsAnd = tokens.joinToString(" AND ") { "$it*" }
                val ftsOr = tokens.joinToString(" OR ") { "$it*" }
                val results = mutableListOf<String>()

                // 1. Priorite absolue : correspondance exacte/partielle sur Nom (ex: "Migraine")
                if (nomCol != null) {
                    val sqlNom = "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? AND LOWER(\"$nomCol\") LIKE ? ORDER BY CASE WHEN LOWER(\"$nomCol\") = ? THEN 0 ELSE 1 END, LENGTH(\"$nomCol\") ASC, bm25(\"$tableName\") ASC LIMIT ?"
                    runCatching {
                        conn.prepare(sqlNom).use { stmt ->
                            stmt.bindText(1, ftsAnd)
                            stmt.bindText(2, "%$cleanQ%")
                            stmt.bindText(3, cleanQ)
                            stmt.bindLong(4, limit.toLong())
                            collectRows(stmt, results)
                        }
                    }
                }

                // 2. Sinon recherche FTS5 + BM25 sur l'ensemble (symptomes / contenu)
                if (results.isEmpty()) {
                    val attempts = listOf(
                        "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? ORDER BY bm25(\"$tableName\") ASC LIMIT ?" to ftsAnd,
                        "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? ORDER BY bm25(\"$tableName\") ASC LIMIT ?" to ftsOr,
                        "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? LIMIT ?" to ftsAnd
                    )
                    for ((sql, expr) in attempts) {
                        if (results.isNotEmpty()) break
                        runCatching {
                            conn.prepare(sql).use { stmt ->
                                stmt.bindText(1, expr)
                                stmt.bindLong(2, limit.toLong())
                                collectRows(stmt, results)
                            }
                        }
                    }
                }

                results.joinToString("\n\n---\n\n").ifBlank { "Aucun résultat dans ${file.name}." }
            }
        }
    }

    private fun collectRows(stmt: androidx.sqlite.SQLiteStatement, out: MutableList<String>) {
        while (stmt.step()) {
            val sb = StringBuilder()
            for (i in 0 until stmt.getColumnCount()) {
                if (!stmt.isNull(i)) {
                    val cName = stmt.getColumnName(i)
                    val cVal = stmt.getText(i).trim()
                    if (cVal.isNotBlank() && cVal.lowercase() !in setOf("none", "nan", "null")) {
                        sb.append("- **").append(cName).append("** : ").append(cVal.take(1800)).append('\n')
                    }
                }
            }
            if (sb.isNotEmpty()) out += sb.toString().trim()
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

    private fun getTableColumns(conn: SQLiteConnection, table: String): List<String> = buildList {
        conn.prepare("PRAGMA table_info(\"$table\")").use { stmt ->
            while (stmt.step()) if (!stmt.isNull(1)) add(stmt.getText(1))
        }
    }
}
