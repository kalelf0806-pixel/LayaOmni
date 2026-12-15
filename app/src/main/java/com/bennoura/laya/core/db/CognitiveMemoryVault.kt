package com.bennoura.laya.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.bennoura.laya.cognition.*
import com.bennoura.laya.core.storage.LayaLogger
import com.bennoura.laya.core.storage.StorageGuard
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import java.io.File
import java.nio.*
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.*

data class MemoryTrace(val rowId: Long, val traceId: String, val createdAt: String, val domaine: String, val entites: String, val motsCles: String, val liensAssoc: String, val statut: String, val valence: Int, val sourceRef: String, val contenu: String)

class CognitiveMemoryVault(private val storageGuard: StorageGuard, private val logger: LayaLogger? = null, var embedder: (suspend (String) -> FloatArray?)? = null) {
    private val driver = BundledSQLiteDriver()
    private val dbMutex = Mutex()
    val workingMemory = CognitiveWorkingMemoryBuffer(16)
    private fun dbFile() = File(storageGuard.memoireDir, "laya_cognitive_v3.db")
    private fun pendingFile() = File(storageGuard.memoireDir, "laya_cognitive_v3.pending")
    private fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun toBlob(v: FloatArray): ByteArray = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putFloat(it) } }.array()
    private fun fromBlob(b: ByteArray): FloatArray = if (b.isEmpty() || b.size % 4 != 0) FloatArray(0) else ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).let { buf -> FloatArray(b.size / 4) { buf.getFloat() } }

    private fun ensureSchema(c: SQLiteConnection) {
        listOf(
            "PRAGMA journal_mode=WAL;", "PRAGMA foreign_keys=ON;",
            "CREATE TABLE IF NOT EXISTS event_sequence_head(id INTEGER PRIMARY KEY, last_seq INTEGER NOT NULL);",
            "INSERT OR IGNORE INTO event_sequence_head(id, last_seq) VALUES (1, 0);",
            "CREATE TABLE IF NOT EXISTS event_store(global_seq INTEGER PRIMARY KEY, event_id TEXT NOT NULL, stream_id TEXT NOT NULL, occurred_at TEXT NOT NULL, fingerprint TEXT NOT NULL);",
            "CREATE TABLE IF NOT EXISTS cognitive_nodes(node_rowid INTEGER PRIMARY KEY AUTOINCREMENT, node_id TEXT NOT NULL UNIQUE, created_at TEXT NOT NULL, domaine TEXT NOT NULL, entites TEXT NOT NULL, mots_cles TEXT NOT NULL, liens_assoc TEXT NOT NULL, statut TEXT NOT NULL, valence INTEGER NOT NULL, source_ref TEXT NOT NULL, contenu TEXT NOT NULL, fingerprint TEXT NOT NULL, embedding_blob BLOB);",
            "CREATE TABLE IF NOT EXISTS cognitive_edges(edge_id TEXT PRIMARY KEY, from_id TEXT NOT NULL, to_id TEXT NOT NULL, predicate TEXT NOT NULL, recorded_at TEXT NOT NULL);",
            "CREATE VIRTUAL TABLE IF NOT EXISTS cognitive_fts USING fts5(node_id UNINDEXED, domaine, entites, mots_cles, liens_assoc, contenu, tokenize='unicode61');"
        ).forEach { sql -> c.prepare(sql).use { it.step() } }
    }

    fun pushToWorkingMemory(content: String, kind: WorkingMemoryItemKind = WorkingMemoryItemKind.ACTIVE_OBJECTIVE, priority: Int = 5) {
        if (content.isBlank()) return
        val now = Instant.now()
        val sub = when (kind) {
            WorkingMemoryItemKind.PERCEPTUAL_CUE -> WorkingMemorySubsystem.VISUOSPATIAL_SKETCHPAD
            WorkingMemoryItemKind.LEXICAL_CUE -> WorkingMemorySubsystem.PHONOLOGICAL_LOOP
            WorkingMemoryItemKind.RECALL -> WorkingMemorySubsystem.EPISODIC_BUFFER
            else -> WorkingMemorySubsystem.CENTRAL_EXECUTIVE
        }
        runCatching { workingMemory.upsert(CognitiveWorkingMemoryItem(CognitiveId.generate(), kind, sub, content.take(1500), emptyList(), now, now.plus(45, ChronoUnit.MINUTES), priority), now) }
    }

    suspend fun addTrace(domaine: String, entites: String, motsCles: String, liensAssoc: String, statut: String, valence: Int, sourceRef: String, contenu: String): Result<MemoryTrace> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            runCatching {
                val id = "n_" + UUID.randomUUID().toString().replace("-", "").take(12)
                val nowIso = Instant.now().toString()
                val ds = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.FRANCE).format(Date())
                val d = domaine.trim().ifBlank { "General" }
                val s = statut.trim().uppercase().ifBlank { "ACTIF" }
                val v = valence.coerceIn(1, 5)
                val fp = sha256("$d|$entites|$contenu")
                val vec = runCatching { embedder?.invoke(contenu.trim()) }.getOrNull()
                val blob = if (vec != null && vec.isNotEmpty()) toBlob(vec) else ByteArray(0)
                runCatching { pendingFile().parentFile?.mkdirs(); pendingFile().writeText("$id|$nowIso|$fp") }
                var rid = 0L
                driver.open(dbFile().absolutePath).use { c ->
                    ensureSchema(c)
                    c.prepare("BEGIN IMMEDIATE TRANSACTION").use { it.step() }
                    try {
                        var ns = 1L
                        c.prepare("SELECT last_seq FROM event_sequence_head WHERE id=1").use { q -> if (q.step()) ns = q.getLong(0) + 1L }
                        c.prepare("UPDATE event_sequence_head SET last_seq=? WHERE id=1").use { q -> q.bindLong(1, ns); q.step() }
                        c.prepare("INSERT INTO event_store VALUES (?,?,?,?,?)").use { q -> q.bindLong(1, ns); q.bindText(2, "e_" + UUID.randomUUID().toString().take(10)); q.bindText(3, id); q.bindText(4, nowIso); q.bindText(5, fp); q.step() }
                        c.prepare("INSERT INTO cognitive_nodes(node_id,created_at,domaine,entites,mots_cles,liens_assoc,statut,valence,source_ref,contenu,fingerprint,embedding_blob) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)").use { q ->
                            q.bindText(1, id); q.bindText(2, ds); q.bindText(3, d); q.bindText(4, entites.trim()); q.bindText(5, motsCles.trim()); q.bindText(6, liensAssoc.trim()); q.bindText(7, s); q.bindLong(8, v.toLong()); q.bindText(9, sourceRef.trim()); q.bindText(10, contenu.trim()); q.bindText(11, fp)
                            if (blob.isNotEmpty()) q.bindBlob(12, blob) else q.bindNull(12); q.step()
                        }
                        c.prepare("SELECT last_insert_rowid()").use { q -> if (q.step()) rid = q.getLong(0) }
                        c.prepare("INSERT INTO cognitive_fts(rowid,node_id,domaine,entites,mots_cles,liens_assoc,contenu) VALUES (?,?,?,?,?,?,?)").use { q ->
                            q.bindLong(1, rid); q.bindText(2, id); q.bindText(3, d); q.bindText(4, entites.trim()); q.bindText(5, motsCles.trim()); q.bindText(6, liensAssoc.trim()); q.bindText(7, contenu.trim()); q.step()
                        }
                        val anchor = entites.split(',', ';').map { it.trim() }.firstOrNull { it.length >= 3 } ?: d
                        val neighbors = mutableListOf<String>()
                        c.prepare("SELECT node_id FROM cognitive_nodes WHERE node_id != ? AND (domaine = ? OR entites LIKE ?) ORDER BY node_rowid DESC LIMIT 3").use { q ->
                            q.bindText(1, id); q.bindText(2, d); q.bindText(3, "%$anchor%"); while (q.step()) neighbors += q.getText(0)
                        }
                        neighbors.forEach { tid ->
                            c.prepare("INSERT OR IGNORE INTO cognitive_edges VALUES (?,?,?,'RELATED_TO',?)").use { q ->
                                q.bindText(1, "ed_" + UUID.randomUUID().toString().take(10)); q.bindText(2, id); q.bindText(3, tid); q.bindText(4, nowIso); q.step()
                            }
                        }
                        c.prepare("COMMIT").use { it.step() }
                    } catch (e: Exception) { runCatching { c.prepare("ROLLBACK").use { it.step() } }; throw e }
                }
                runCatching { pendingFile().delete() }
                pushToWorkingMemory(contenu.trim(), WorkingMemoryItemKind.RECALL, v)
                MemoryTrace(rid, id, ds, d, entites, motsCles, liensAssoc, s, v, sourceRef, contenu.trim())
            }
        }
    }

    suspend fun recallRelevant(query: String, limit: Int = 4, maxChars: Int = 1200): List<MemoryTrace> = withContext(Dispatchers.IO) {
        val f = dbFile(); if (!f.exists()) return@withContext emptyList()
        val toks = query.trim().lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().split(Regex("\\s+")).map { it.replace("\"", "") }.filter { it.length >= 3 }.distinct().take(8)
        if (toks.isEmpty()) return@withContext emptyList()
        runCatching {
            driver.open(f.absolutePath).use { c ->
                ensureSchema(c)
                val cand = linkedMapOf<String, Pair<MemoryTrace, ByteArray>>()
                val sql = "SELECT n.node_rowid, n.node_id, n.created_at, n.domaine, n.entites, n.mots_cles, n.liens_assoc, n.statut, n.valence, n.source_ref, n.contenu, n.embedding_blob FROM cognitive_fts f JOIN cognitive_nodes n ON n.node_rowid = f.rowid WHERE cognitive_fts MATCH ? ORDER BY CASE WHEN n.statut = 'ACTIF' THEN 0 ELSE 1 END, bm25(cognitive_fts) ASC LIMIT ?"
                for (expr in listOf(toks.joinToString(" AND ") { "\"$it\"*" }, toks.joinToString(" OR ") { "\"$it\"*" })) {
                    if (cand.size >= limit * 2) break
                    runCatching { c.prepare(sql).use { s -> s.bindText(1, expr); s.bindLong(2, (limit * 2).toLong()); while (s.step()) { val nid = s.getText(1); if (nid !in cand) cand[nid] = MemoryTrace(s.getLong(0), nid, s.getText(2), s.getText(3), s.getText(4), s.getText(5), s.getText(6), s.getText(7), s.getLong(8).toInt(), s.getText(9), s.getText(10)) to (if (s.isNull(11)) ByteArray(0) else s.getBlob(11)) } } }
                }
                val qV = runCatching { embedder?.invoke(query.trim()) }.getOrNull()
                val tot = cand.size.coerceAtLeast(1)
                cand.values.mapIndexed { i, p -> p.first to ((1.0 - i.toDouble() / tot) + (if (qV != null && p.second.isNotEmpty()) cosine(qV, fromBlob(p.second)) else 0.0)) }.sortedByDescending { it.second }.map { it.first }.take(limit)
            }
        }.getOrDefault(emptyList())
    }

    suspend fun listAll(limit: Int = 40): List<MemoryTrace> = withContext(Dispatchers.IO) {
        val f = dbFile(); if (!f.exists()) return@withContext emptyList()
        runCatching { driver.open(f.absolutePath).use { c -> ensureSchema(c); buildList { c.prepare("SELECT node_rowid, node_id, created_at, domaine, entites, mots_cles, liens_assoc, statut, valence, source_ref, contenu FROM cognitive_nodes ORDER BY node_rowid DESC LIMIT ?").use { q -> q.bindLong(1, limit.toLong()); while (q.step()) add(MemoryTrace(q.getLong(0), q.getText(1), q.getText(2), q.getText(3), q.getText(4), q.getText(5), q.getText(6), q.getText(7), q.getLong(8).toInt(), q.getText(9), q.getText(10))) } } } }.getOrDefault(emptyList())
    }

    suspend fun toggleStatus(rowId: Long): String? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val f = dbFile(); if (!f.exists()) return@withLock null
            runCatching { driver.open(f.absolutePath).use { c -> ensureSchema(c); var st = "ACTIF"; c.prepare("SELECT statut FROM cognitive_nodes WHERE node_rowid=?").use { q -> q.bindLong(1, rowId); if (!q.step()) return@use null; st = q.getText(0) }; val nx = if (st == "ACTIF") "ABANDONNE" else "ACTIF"; c.prepare("UPDATE cognitive_nodes SET statut=? WHERE node_rowid=?").use { q -> q.bindText(1, nx); q.bindLong(2, rowId); q.step() }; nx } }.getOrNull()
        }
    }

    suspend fun deleteTrace(rowId: Long) = withContext(Dispatchers.IO) { dbMutex.withLock { val f = dbFile(); if (f.exists()) runCatching { driver.open(f.absolutePath).use { c -> ensureSchema(c); c.prepare("DELETE FROM cognitive_fts WHERE rowid=?").use { q -> q.bindLong(1, rowId); q.step() }; c.prepare("DELETE FROM cognitive_nodes WHERE node_rowid=?").use { q -> q.bindLong(1, rowId); q.step() } } } } }
    suspend fun updateTraceContent(rowId: Long, newC: String): Boolean = withContext(Dispatchers.IO) { dbMutex.withLock { val f = dbFile(); if (!f.exists() || newC.isBlank()) return@withLock false; runCatching { driver.open(f.absolutePath).use { c -> ensureSchema(c); c.prepare("UPDATE cognitive_nodes SET contenu=? WHERE node_rowid=?").use { q -> q.bindText(1, newC.trim()); q.bindLong(2, rowId); q.step() }; c.prepare("UPDATE cognitive_fts SET contenu=? WHERE rowid=?").use { q -> q.bindText(1, newC.trim()); q.bindLong(2, rowId); q.step() } }; true }.getOrDefault(false) } }
    suspend fun archiveTrace(rowId: Long): Boolean = withContext(Dispatchers.IO) { dbMutex.withLock { val f = dbFile(); if (!f.exists()) return@withLock false; runCatching { driver.open(f.absolutePath).use { c -> ensureSchema(c); c.prepare("UPDATE cognitive_nodes SET statut='ABANDONNE' WHERE node_rowid=?").use { q -> q.bindLong(1, rowId); q.step() } }; true }.getOrDefault(false) } }
    suspend fun count(): Int = withContext(Dispatchers.IO) { val f = dbFile(); if (!f.exists()) return@withContext 0; runCatching { driver.open(f.absolutePath).use { c -> ensureSchema(c); c.prepare("SELECT COUNT(*) FROM cognitive_nodes").use { q -> if (q.step()) q.getLong(0).toInt() else 0 } } }.getOrDefault(0) }

    fun formatForPrompt(traces: List<MemoryTrace>, maxChars: Int): String {
        val wm = runCatching { workingMemory.snapshot(Instant.now()) }.getOrDefault(emptyList())
        if (traces.isEmpty() && wm.isEmpty()) return ""
        return buildString {
            if (wm.isNotEmpty()) { append("=== MEMOIRE DE TRAVAIL (Baddeley) ===\n"); wm.take(5).forEach { append("- [${it.subsystem.name}] ${it.content}\n") } }
            if (traces.isNotEmpty()) { append("=== MEMOIRE HYBRIDE CANONIQUE (Graphe + FTS5/BM25 + Vecteurs) ===\n"); traces.forEach { t -> append("- [${t.statut}] (${t.createdAt} | ${t.domaine}) : ${t.contenu}\n") } }
        }.let { if (maxChars == Int.MAX_VALUE) it else it.take(maxChars) }
    }

    private fun cosine(a: FloatArray, b: FloatArray): Double { if (a.size != b.size || a.isEmpty()) return 0.0; var d = 0.0; var na = 0.0; var nb = 0.0; for (i in a.indices) { val x = a[i].toDouble(); val y = b[i].toDouble(); d += x * y; na += x * x; nb += y * y }; return if (na == 0.0 || nb == 0.0) 0.0 else d / (kotlin.math.sqrt(na) * kotlin.math.sqrt(nb)) }
}
