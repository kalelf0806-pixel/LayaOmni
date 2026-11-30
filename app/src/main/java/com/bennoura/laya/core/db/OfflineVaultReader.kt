package com.bennoura.laya.core.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class OfflineVaultReader {
    suspend fun searchDatabase(dbPath: String, userQuery: String, limit: Int = 4): Result<String> = withContext(Dispatchers.IO) {
        val file = File(dbPath)
        if (!file.exists() || !file.canRead()) {
            return@withContext Result.failure(IllegalStateException("Base SQLite inaccessible : $dbPath"))
        }
        val tokens = userQuery.lowercase().replace(Regex("[^a-z0-9à-ÿ]+"), " ")
            .trim().split(Regex("\\s+")).filter { it.length >= 3 }.take(6)
        if (tokens.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Requête trop courte."))

        runCatching {
            val driver = BundledSQLiteDriver()
            val connection = driver.open(file.absolutePath)
            
            try {
                val tableName = findFtsTable(connection) ?: error("Aucune table FTS5 trouvée")
                val cols = getTableColumns(connection, tableName)
                val ftsAnd = tokens.joinToString(" AND ") { "$it*" }
                val ftsOr = tokens.joinToString(" OR ") { "$it*" }
                var resultsString = ""

                for (qExpr in listOf(ftsAnd, ftsOr)) {
                    if (resultsString.isNotBlank()) break
                    val stmt = connection.prepare("SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? LIMIT ?")
                    stmt.bindText(1, qExpr)
                    stmt.bindLong(2, limit.toLong())
                    val results = mutableListOf<String>()
                    while (stmt.step()) {
                        val sb = StringBuilder()
                        for (i in 0 until stmt.columnCount) {
                            val cVal = stmt.getText(i)?.trim().orEmpty()
                            if (cVal.isNotBlank() && cVal.lowercase() !in setOf("none", "nan", "null")) {
                                sb.append("- **").append(stmt.getColumnName(i)).append("** : ").append(cVal.take(1800)).append('\n')
                            }
                        }
                        if (sb.isNotEmpty()) results += sb.toString().trim()
                    }
                    stmt.close()
                    if (results.isNotEmpty()) resultsString = results.joinToString("\n\n---\n\n")
                }
                resultsString.ifBlank { "Aucun résultat trouvé." }
            } finally {
                connection.close()
            }
        }
    }

    private fun findFtsTable(db: androidx.sqlite.SQLiteConnection): String? {
        val stmt = db.prepare("SELECT name FROM sqlite_master WHERE type='table' AND (sql LIKE '%FTS5%' OR sql LIKE '%FTS5%')")
        val name = if (stmt.step()) stmt.getText(0) else null
        stmt.close()
        return name
    }

    private fun getTableColumns(db: androidx.sqlite.SQLiteConnection, table: String): List<String> = buildList {
        val stmt = db.prepare("PRAGMA table_info(\"$table\")")
        while (stmt.step()) {
            add(stmt.getText(1))
        }
        stmt.close()
    }
}
