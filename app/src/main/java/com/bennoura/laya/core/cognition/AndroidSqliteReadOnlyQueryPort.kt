package com.bennoura.laya.core.cognition

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.bennoura.laya.cognition.SqliteQueryPortConfig
import com.bennoura.laya.cognition.SqliteReadOnlyQueryPort
import com.bennoura.laya.cognition.SqliteRow

/**
 * Android-native adapter for the pure-JVM cognitive SQLite repositories.
 * The file must already exist in app-private or external runtime storage.
 */
public class AndroidSqliteReadOnlyQueryPort private constructor(
    private val database: SQLiteDatabase,
    private val config: SqliteQueryPortConfig
) : SqliteReadOnlyQueryPort {
    init {
        check(database.isReadOnly) { "Android SQLite database must be opened read-only" }
    }

    override fun query(sql: String, parameters: List<Any?>): List<SqliteRow> {
        val arguments = parameters.map { it?.toString() }.toTypedArray()
        val cursor = database.rawQuery(sql, arguments)
        return try {
            buildList {
                while (cursor.moveToNext()) {
                    check(size < config.maximumRows) {
                        "SQLite query exceeded the configured row limit of " + config.maximumRows
                    }
                    add(cursor.toSqliteRow())
                }
            }
        } finally {
            cursor.close()
        }
    }

    override fun close() {
        database.close()
    }

    public companion object {
        /** Opens a database file without write access; no copy or background work is performed. */
        public fun openReadOnly(
            path: String,
            config: SqliteQueryPortConfig = SqliteQueryPortConfig()
        ): AndroidSqliteReadOnlyQueryPort {
            require(path.isNotBlank()) { "SQLite path must not be blank" }
            val database = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY)
            return try {
                // OPEN_READONLY already enforces the native write barrier. Some Android
                // SQLite versions reject PRAGMA query_only on a read-only handle, so this
                // additional defense must never prevent an otherwise valid read-only open.
                runCatching {
                    database.rawQuery("PRAGMA query_only = ON", null).use { it.moveToFirst() }
                }
                AndroidSqliteReadOnlyQueryPort(database, config)
            } catch (failure: Throwable) {
                database.close()
                throw failure
            }
        }
    }
}

private fun Cursor.toSqliteRow(): SqliteRow {
    val values = LinkedHashMap<String, Any?>(columnCount)
    for (index in 0 until columnCount) {
        values[getColumnName(index)] = when (getType(index)) {
            Cursor.FIELD_TYPE_NULL -> null
            Cursor.FIELD_TYPE_INTEGER -> getLong(index)
            Cursor.FIELD_TYPE_FLOAT -> getDouble(index)
            Cursor.FIELD_TYPE_STRING -> getString(index)
            Cursor.FIELD_TYPE_BLOB -> getBlob(index)
            else -> null
        }
    }
    return SqliteRow(values)
}
