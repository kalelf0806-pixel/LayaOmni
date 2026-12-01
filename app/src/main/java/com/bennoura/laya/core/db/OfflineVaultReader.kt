package com.bennoura.laya.core.db

import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class OfflineVaultReader {
    suspend fun searchDatabase(dbPath: String, userQuery: String, limit: Int = 5): Result<String> = withContext(Dispatchers.IO) {
        val file = File(dbPath)
        if (!file.exists() || !file.canRead()) {
            return@withContext Result.failure(IllegalStateException("Base SQLite inaccessible : $dbPath (active l'accès fichiers dans Système)."))
        }
        val tokens = userQuery.lowercase().replace(Regex("[^a-z0-9à-ÿ]+"), " ")
            .trim().split(Regex("\\s+")).filter { it.length >= 3 }.take(6)
        if (tokens.isEmpty()) return@withContext Result.failure(IllegalArgumentException("Requête trop courte (min 3 lettres)."))

        runCatching {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val tableName = findFtsTable(db) ?: error("Aucune table FTS trouvée dans ${file.name}")
                val cols = getTableColumns(db, tableName)
                val ftsAnd = tokens.joinToString(" AND ") { "$it*" }
                val ftsOr = tokens.joinToString(" OR ") { "$it*" }
                val results = mutableListOf<String>()

                val queries = listOf(
                    "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? ORDER BY bm25(\"$tableName\") ASC LIMIT ?" to ftsAnd,
                    "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? ORDER BY bm25(\"$tableName\") ASC LIMIT ?" to ftsOr,
                    "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? LIMIT ?" to ftsAnd,
                    "SELECT * FROM \"$tableName\" WHERE \"$tableName\" MATCH ? LIMIT ?" to ftsOr
                )
                for ((sql, expr) in queries) {
                    if (results.isNotEmpty()) break
                    runCatching {
                        db.rawQuery(sql, arrayOf(expr, limit.toString())).use { cur ->
                            while (cur.moveToNext()) {
                                val sb = StringBuilder()
                                for (i in 0 until cur.columnCount) {
                                    val cName = cur.getColumnName(i)
                                    val cVal = cur.getString(i)?.trim().orEmpty()
                                    if (cVal.isNotBlank() && cVal.lowercase() !in setOf("none", "nan", "null")) {
                                        sb.append("- **").append(cName).append("** : ").append(cVal.take(1800)).append('\n')
                                    }
                                }
                                if (sb.isNotEmpty()) results += sb.toString().trim()
                            }
                        }
                    }
                }
                if (results.isEmpty() && cols.isNotEmpty()) {
                    db.rawQuery("SELECT * FROM \"$tableName\" WHERE \"${cols.first()}\" LIKE ? LIMIT ?", arrayOf("%${tokens.first()}%", limit.toString())).use { cur ->
                        while (cur.moveToNext()) {
                            val sb = StringBuilder()
                            for (i in 0 until cur.columnCount) {
                                val v = cur.getString(i)?.trim().orEmpty()
                                if (v.isNotBlank()) sb.append("- **${cur.getColumnName(i)}** : ${v.take(1200)}\n")
                            }
                            if (sb.isNotEmpty()) results += sb.toString().trim()
                        }
                    }
                }
                results.joinToString("\n\n---\n\n").ifBlank { "Aucun résultat dans ${file.name}." }
            }
        }
    }

    private fun findFtsTable(db: SQLiteDatabase): String? {
        db.rawQuery("SELECT name, sql FROM sqlite_master WHERE type='table'", null).use { c ->
            val tables = mutableListOf<Pair<String, String>>()
            while (c.moveToNext()) tables += (c.getString(0).orEmpty() to c.getString(1).orEmpty())
            return tables.firstOrNull { "fts" in it.first.lowercase() || "fts" in it.second.lowercase() }?.first
                ?: tables.firstOrNull { !it.first.startsWith("sqlite_") }?.first
        }
    }

    private fun getTableColumns(db: SQLiteDatabase, table: String): List<String> = buildList {
        db.rawQuery("PRAGMA table_info(\"$table\")", null).use { c ->
            val idx = c.getColumnIndex("name")
            while (c.moveToNext()) if (idx >= 0) add(c.getString(idx))
        }
    }
}
