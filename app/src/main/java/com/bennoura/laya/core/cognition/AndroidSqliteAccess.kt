package com.bennoura.laya.core.cognition

import androidx.sqlite.SQLite
import androidx.sqlite.driver.bundled.BundledSQLite
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

/**
 * Read-only SQLite adapter shared by cognition and offline medical search.
 * AndroidX BundledSQLiteDriver is preferred: its bundled engine enables FTS5,
 * so MATCH and bm25() do not depend on the Android system SQLite version.
 * The platform engine is only a compatibility fallback when the native
 * bundled library cannot be loaded.
 */
internal interface ReadOnlySqliteHandle : AutoCloseable {
    val isReadOnly: Boolean
    fun query(
        sql: String,
        parameters: List<String?> = emptyList(),
        maximumRows: Int = Int.MAX_VALUE
    ): List<Map<String, Any?>>
}

internal object AndroidSqliteAccess {
    fun open(path: String): ReadOnlySqliteHandle {
        require(path.isNotBlank()) { "SQLite path must not be blank" }
        return try {
            val flags = BundledSQLite.SQLITE_OPEN_READONLY or BundledSQLite.SQLITE_OPEN_FULLMUTEX
            BundledReadOnlyHandle(BundledSQLiteDriver().open(path, flags))
        } catch (unavailable: LinkageError) {
            openPlatform(path)
        }
    }

    private fun openPlatform(path: String): ReadOnlySqliteHandle {
        val database = android.database.sqlite.SQLiteDatabase.openDatabase(
            path,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READONLY or
                android.database.sqlite.SQLiteDatabase.NO_LOCALIZED_COLLATORS
        )
        return PlatformReadOnlyHandle(database)
    }

    private class BundledReadOnlyHandle(
        private val connection: androidx.sqlite.SQLiteConnection
    ) : ReadOnlySqliteHandle {
        override val isReadOnly: Boolean = true

        override fun query(
            sql: String,
            parameters: List<String?>,
            maximumRows: Int
        ): List<Map<String, Any?>> = connection.prepare(sql).use { statement ->
            parameters.forEachIndexed { index, value ->
                if (value == null) statement.bindNull(index + 1)
                else statement.bindText(index + 1, value)
            }
            buildList {
                while (statement.step()) {
                    check(size < maximumRows) {
                        "SQLite query exceeded the configured row limit of $maximumRows"
                    }
                    val row = LinkedHashMap<String, Any?>(statement.getColumnCount())
                    for (index in 0 until statement.getColumnCount()) {
                        row[statement.getColumnName(index)] = when (statement.getColumnType(index)) {
                            SQLite.SQLITE_DATA_NULL -> null
                            SQLite.SQLITE_DATA_INTEGER -> statement.getLong(index)
                            SQLite.SQLITE_DATA_FLOAT -> statement.getDouble(index)
                            SQLite.SQLITE_DATA_TEXT -> statement.getText(index)
                            SQLite.SQLITE_DATA_BLOB -> statement.getBlob(index)
                            else -> null
                        }
                    }
                    add(row)
                }
            }
        }

        override fun close() = connection.close()
    }

    private class PlatformReadOnlyHandle(
        private val database: android.database.sqlite.SQLiteDatabase
    ) : ReadOnlySqliteHandle {
        override val isReadOnly: Boolean
            get() = database.isReadOnly

        override fun query(
            sql: String,
            parameters: List<String?>,
            maximumRows: Int
        ): List<Map<String, Any?>> {
            val cursor = database.rawQuery(sql, parameters.toTypedArray())
            return try {
                cursor.readRows(maximumRows)
            } finally {
                cursor.close()
            }
        }

        override fun close() = database.close()
    }
}

private fun android.database.Cursor.readRows(maximumRows: Int): List<Map<String, Any?>> =
    buildList {
        while (moveToNext()) {
            check(size < maximumRows) {
                "SQLite query exceeded the configured row limit of $maximumRows"
            }
            val row = LinkedHashMap<String, Any?>(columnCount)
            for (index in 0 until columnCount) {
                row[getColumnName(index)] = when (getType(index)) {
                    android.database.Cursor.FIELD_TYPE_NULL -> null
                    android.database.Cursor.FIELD_TYPE_INTEGER -> getLong(index)
                    android.database.Cursor.FIELD_TYPE_FLOAT -> getDouble(index)
                    android.database.Cursor.FIELD_TYPE_STRING -> getString(index)
                    android.database.Cursor.FIELD_TYPE_BLOB -> getBlob(index)
                    else -> null
                }
            }
            add(row)
        }
    }
