package com.bennoura.laya.core.cognition

/**
 * Read-only SQLite adapter shared by cognition and offline medical search.
 * Requery's bundled SQLite is the primary engine; Android's system engine is
 * only a compatibility fallback when the native bundled library cannot load.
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
            val readOnlyFlags =
                io.requery.android.database.sqlite.SQLiteDatabase.OPEN_READONLY or
                    io.requery.android.database.sqlite.SQLiteDatabase.NO_LOCALIZED_COLLATORS
            val database = io.requery.android.database.sqlite.SQLiteDatabase.openDatabase(
                path,
                null,
                readOnlyFlags
            )
            RequeryReadOnlyHandle(database)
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

    private class RequeryReadOnlyHandle(
        private val database: io.requery.android.database.sqlite.SQLiteDatabase
    ) : ReadOnlySqliteHandle {
        override val isReadOnly: Boolean
            get() = database.isReadOnly

        override fun query(sql: String, parameters: List<String?>, maximumRows: Int): List<Map<String, Any?>> {
            val cursor = database.rawQuery(sql, parameters.toTypedArray())
            return try {
                cursor.readRows(maximumRows)
            } finally {
                cursor.close()
            }
        }

        override fun close() = database.close()
    }

    private class PlatformReadOnlyHandle(
        private val database: android.database.sqlite.SQLiteDatabase
    ) : ReadOnlySqliteHandle {
        override val isReadOnly: Boolean
            get() = database.isReadOnly

        override fun query(sql: String, parameters: List<String?>, maximumRows: Int): List<Map<String, Any?>> {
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
            check(size < maximumRows) { "SQLite query exceeded the configured row limit of $maximumRows" }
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
