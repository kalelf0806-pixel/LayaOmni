package com.bennoura.laya.core.cognition

import com.bennoura.laya.cognition.SqliteQueryPortConfig
import com.bennoura.laya.cognition.SqliteReadOnlyQueryPort
import com.bennoura.laya.cognition.SqliteRow

/**
 * Read-only adapter for the pure-JVM cognitive repositories.
 * Bundled requery SQLite (FTS5/BM25) is preferred over Android's system SQLite.
 */
public class AndroidSqliteReadOnlyQueryPort private constructor(
    private val database: ReadOnlySqliteHandle,
    private val config: SqliteQueryPortConfig
) : SqliteReadOnlyQueryPort {
    init {
        check(database.isReadOnly) { "Android SQLite database must be opened read-only" }
    }

    override fun query(sql: String, parameters: List<Any?>): List<SqliteRow> {
        val rows = database.query(sql, parameters.map { it?.toString() })
        check(rows.size <= config.maximumRows) {
            "SQLite query exceeded the configured row limit of " + config.maximumRows
        }
        return rows.map(::SqliteRow)
    }

    override fun close() {
        database.close()
    }

    public companion object {
        /** Opens a database without write access; no copy or background work is performed. */
        public fun openReadOnly(
            path: String,
            config: SqliteQueryPortConfig = SqliteQueryPortConfig()
        ): AndroidSqliteReadOnlyQueryPort {
            require(path.isNotBlank()) { "SQLite path must not be blank" }
            val database = AndroidSqliteAccess.open(path)
            return try {
                AndroidSqliteReadOnlyQueryPort(database, config)
            } catch (failure: Throwable) {
                database.close()
                throw failure
            }
        }
    }
}
