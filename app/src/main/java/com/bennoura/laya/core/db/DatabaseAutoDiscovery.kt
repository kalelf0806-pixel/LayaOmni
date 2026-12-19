package com.bennoura.laya.core.db

import android.database.sqlite.SQLiteDatabase
import java.io.File

object DatabaseAutoDiscovery {
    data class DiscoveredDb(
        val file: File,
        val role: String,
        val tables: List<String>
    )

    fun scanAll(rootDir: File): List<DiscoveredDb> {
        if (!rootDir.exists()) return emptyList()
        val found = mutableListOf<DiscoveredDb>()
        rootDir.walkTopDown()
            .onEnter { dir -> dir.name !in setOf("backups", ".images_savoirs", ".images_cognitives", "Temp", "Unzipped") }
            .filter { it.isFile && it.extension.equals("db", ignoreCase = true) && it.length() > 0L }
            .forEach { f ->
                val tables = readTables(f)
                val role = classifyRole(f.name.lowercase(), tables)
                found += DiscoveredDb(f, role, tables)
            }
        return found
    }

    fun findByRole(rootDir: File, role: String, fallbackName: String): File =
        scanAll(rootDir).firstOrNull { it.role == role }?.file
            ?: File(File(rootDir, "Memoire"), fallbackName)

    private fun readTables(file: File): List<String> = runCatching {
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }
        }
    }.getOrDefault(emptyList())

    private fun classifyRole(lowerName: String, tables: List<String>): String {
        val tset = tables.map { it.lowercase() }.toSet()
        return when {
            "cognitive_nodes" in tset || "laya_cognitive" in lowerName || "cognition_ref" in lowerName -> "CERVEAU_COGNITIF"
            "medical_fts" in tset || "medical" in lowerName -> "ENCYCLOPEDIE_MEDICALE"
            "metiers" in tset && "competences" in tset || "rom" in lowerName -> "ANNUAIRE_ROME"
            "lexique" in tset && "concepts" in tset || "lexicon" in lowerName -> "LEXIQUE_FR"
            "saved_chats" in tset || "laya_unified" in lowerName -> "MEMOIRE_UNIFIEE"
            tset.any { "fts" in it } -> "BASE_CUSTOM_FTS5"
            else -> "BASE_SQLITE_EXTERNE"
        }
    }
}
