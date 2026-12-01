package com.bennoura.laya.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class OfflineVaultReader {
    private val driver = BundledSQLiteDriver()

    suspend fun searchDatabase(dbPath: String, userQuery: String, limit: Int = 5): Result<String> = withContext(Dispatchers.IO) {
        val file = File(dbPath)
        if (!file.exists() || !file.canRead()) {
            return@withContext Result.failure(IllegalStateException("Base SQLite inaccessible : $dbPath (active l'accès fichiers dans Système)."))
        }
        val tokens = userQuery.lowercase().replace(Regex("[^a-z0-9à-ÿ]+"), " ")
            .trim().split(Regex("\\s+")).filter { it.length >= 3 }.take(6)
        if (tokens.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Requête trop courte (min 3 lettres)."))

        runCatching {
            driver.open(file.absolutePath, SQLITE_OPEN_READONLY).use { conn ->
                val tableName = findFtsTable(conn) ?: error("Aucune table FTS trouvée dans ${file.name}")
                val cols = getTableColumns(conn, tableName)
                val ftsAnd = tokens.joinToString(" AND ") { "$it*" }
                val ftsOr = tokens.joinToString(" OR ") { "$it*" }
                val results = mutableListOf<String>()

                val attempts = listOf(
                    "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? ORDER BY bm25(\"$tableName\") ASC LIMIT ?" to ftsAnd,
                    "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? ORDER BY bm25(\"$tableName\") ASC LIMIT ?" to ftsOr,
                    "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? LIMIT ?" to ftsAnd,
                    "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? LIMIT ?" to ftsOr
                )
                for ((sql, expr) in attempts) {
                    if (results.isNotEmpty()) break
                    runCatching {
                        conn.prepare(sql).use { stmt ->
                            stmt.bindText(1, expr)
                            stmt.bindLong(2, limit.toLong())
                            while (stmt.step()) {
                                val sb = StringBuilder()
                                val colCount = stmt.getColumnCount()
                                for (i in 0 until colCount) {
                                    if (!stmt.isNull(i)) {
                                        val cName = stmt.getColumnName(i)
                                        val cVal = stmt.getText(i).trim()
                                        if (cVal.isNotBlank() && cVal.lowercase() !in setOf("none", "nan", "null")) {
                                            sb.append("- **").append(cName).append("** : ").append(cVal.take(1800)).append('\n')
                                        }
                                    }
                                }
                                if (sb.isNotEmpty()) results += sb.toString().trim()
                            }
                        }
                    }
                }

                if (results.isEmpty() && cols.isNotEmpty()) {
                    conn.prepare("SELECT * FROM \"$tableName\" WHERE \"${cols.first()}\" LIKE ? LIMIT ?").use { stmt ->
                        stmt.bindText(1, "%${tokens.first()}%")
                        stmt.bindLong(2, limit.toLong())
                        while (stmt.step()) {
                            val sb = StringBuilder()
                            for (i in 0 until stmt.getColumnCount()) {
                                if (!stmt.isNull(i)) {
                                    val v = stmt.getText(i).trim()
                                    if (v.isNotBlank()) sb.append("- **${stmt.getColumnName(i)}** : ${v.take(1200)}\n")
                                }
                            }
                            if (sb.isNotEmpty()) results += sb.toString().trim()
                        }
                    }
                }
                results.joinToString("\n\n---\n\n").ifBlank { "Aucun résultat dans ${file.name}." }
            }
        }
    }

    private fun findFtsTable(conn: SQLiteConnection): String? {
        val tables = mutableListOf<Pair<String, String>>()
        conn.prepare("SELECT name, sql FROM sqlite_master WHERE type='table'").use { stmt ->
            while (stmt.step()) {
                val n = if (!stmt.isNull(0)) stmt.getText(0) else ""
                val s = if (!stmt.isNull(1)) stmt.getText(1) else ""
                tables += n to s
            }
        }
        return tables.firstOrNull { "fts" in it.first.lowercase() || "fts" in it.second.lowercase() }?.first
            ?: tables.firstOrNull { !it.first.startsWith("sqlite_") }?.first
    }

    private fun getTableColumns(conn: SQLiteConnection, table: String): List<String> = buildList {
        conn.prepare("PRAGMA table_info(\"$table\")").use { stmt ->
            while (stmt.step()) {
                if (!stmt.isNull(1)) add(stmt.getText(1))
            }
        }
    }
}
