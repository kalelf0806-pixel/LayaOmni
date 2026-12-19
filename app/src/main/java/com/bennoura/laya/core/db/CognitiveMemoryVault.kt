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

data class MemoryTrace(
    val rowId: Long,
    val traceId: String,
    val createdAt: String,
    val domaine: String,
    val entites: String,
    val motsCles: String,
    val liensAssoc: String,
    val statut: String,
    val valence: Int,
    val sourceRef: String,
    val contenu: String,
    val memorySystem: String = "SEMANTIC",
    val epistemicStatus: String = "OBSERVATION",
    val sourceLocation: String = ""
)

class CognitiveMemoryVault(
    private val storageGuard: StorageGuard,
    private val logger: LayaLogger? = null,
    var embedder: (suspend (String) -> FloatArray?)? = null
) {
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
            "PRAGMA journal_mode=WAL;",
            "PRAGMA foreign_keys=ON;",
            "CREATE TABLE IF NOT EXISTS event_sequence_head(id INTEGER PRIMARY KEY, last_seq INTEGER NOT NULL);",
            "INSERT OR IGNORE INTO event_sequence_head(id, last_seq) VALUES (1, 0);",
            "CREATE TABLE IF NOT EXISTS event_store(global_seq INTEGER PRIMARY KEY, event_id TEXT NOT NULL, stream_id TEXT NOT NULL, occurred_at TEXT NOT NULL, fingerprint TEXT NOT NULL);",
            "CREATE TABLE IF NOT EXISTS cognitive_nodes(node_rowid INTEGER PRIMARY KEY AUTOINCREMENT, node_id TEXT NOT NULL UNIQUE, created_at TEXT NOT NULL, updated_at_ms INTEGER NOT NULL DEFAULT 0, memory_system TEXT NOT NULL DEFAULT 'SEMANTIC', epistemic_status TEXT NOT NULL DEFAULT 'OBSERVATION', domaine TEXT NOT NULL, entites TEXT NOT NULL, mots_cles TEXT NOT NULL, liens_assoc TEXT NOT NULL, statut TEXT NOT NULL, valence INTEGER NOT NULL, source_ref TEXT NOT NULL, source_uri TEXT NOT NULL DEFAULT '', source_location TEXT NOT NULL DEFAULT '', contenu TEXT NOT NULL, fingerprint TEXT NOT NULL, embedding_model TEXT NOT NULL DEFAULT '', embedding_blob BLOB);",
            "CREATE INDEX IF NOT EXISTS idx_nodes_statut_epi ON cognitive_nodes(statut, epistemic_status);",
            "CREATE TABLE IF NOT EXISTS cognitive_edges(edge_id TEXT PRIMARY KEY, from_id TEXT NOT NULL, to_id TEXT NOT NULL, predicate TEXT NOT NULL, weight REAL NOT NULL DEFAULT 1.0, valid_from TEXT NOT NULL DEFAULT '', valid_until TEXT NOT NULL DEFAULT '', recorded_at TEXT NOT NULL);",
            "CREATE VIRTUAL TABLE IF NOT EXISTS cognitive_fts USING fts5(node_id UNINDEXED, domaine, entites, mots_cles, liens_assoc, contenu, tokenize='unicode61 remove_diacritics 2');"
        ).forEach { sql -> c.prepare(sql).use { it.step() } }
    }

    /** Vérifie l'intégrité SHA-256 de la Charte Fondamentale au démarrage. */
    suspend fun verifyCharterIntegrity(): Boolean = withContext(Dispatchers.IO) {
        val f = dbFile(); if (!f.exists()) return@withContext false
        runCatching {
            driver.open(f.absolutePath).use { c ->
                ensureSchema(c)
                var count = 0
                var expectedSha = ""
                c.prepare("SELECT liens_assoc, contenu, fingerprint FROM cognitive_nodes WHERE memory_system='CHARTE_ARCHITECTURE' AND statut='ACTIF' ORDER BY node_rowid ASC").use { q ->
                    while (q.step()) {
                        val assoc = q.getText(0)
                        val body = q.getText(1)
                        val fp = q.getText(2)
                        if (sha256(body) != fp) {
                            logger?.info("Charte", "ALERTE INTÉGRITÉ : empreinte section altérée !")
                            return@use false
                        }
                        if (expectedSha.isBlank() && assoc.startsWith("SHA256_MASTER:")) {
                            expectedSha = assoc.removePrefix("SHA256_MASTER:").trim()
                        }
                        count++
                    }
                }
                val masterFile = File(storageGuard.rootDir(), "Architecture/LAYA_ARCHITECTURE_MAITRE_UNIFIEE_v1.0.md")
                if (masterFile.exists() && expectedSha.isNotBlank()) {
                    val fileSha = sha256(masterFile.readText(Charsets.UTF_8))
                    if (fileSha != expectedSha) {
                        logger?.info("Charte", "ALERTE INTÉGRITÉ : fichier maître modifié ($fileSha != $expectedSha)")
                        return@use false
                    }
                }
                logger?.info("Charte", "Intégrité SHA-256 vérifiée ($count sections NORMATIF_FONDATEUR actives)")
                count > 0
            }
        }.getOrDefault(false)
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

    suspend fun addTrace(
        domaine: String,
        entites: String,
        motsCles: String,
        liensAssoc: String,
        statut: String,
        valence: Int,
        sourceRef: String,
        contenu: String,
        memorySystem: String = "EPISODIC",
        epistemicStatus: String = "OBSERVATION",
        sourceLocation: String = ""
    ): Result<MemoryTrace> = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            runCatching {
                val id = "n_" + UUID.randomUUID().toString().replace("-", "").take(12)
                val nowIso = Instant.now().toString()
                val nowMs = System.currentTimeMillis()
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
                        c.prepare("INSERT INTO cognitive_nodes(node_id,created_at,updated_at_ms,memory_system,epistemic_status,domaine,entites,mots_cles,liens_assoc,statut,valence,source_ref,source_uri,source_location,contenu,fingerprint,embedding_model,embedding_blob) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)").use { q ->
                            q.bindText(1, id); q.bindText(2, ds); q.bindLong(3, nowMs); q.bindText(4, memorySystem); q.bindText(5, epistemicStatus); q.bindText(6, d); q.bindText(7, entites.trim()); q.bindText(8, motsCles.trim()); q.bindText(9, liensAssoc.trim()); q.bindText(10, s); q.bindLong(11, v.toLong()); q.bindText(12, sourceRef.trim()); q.bindText(13, ""); q.bindText(14, sourceLocation.trim()); q.bindText(15, contenu.trim()); q.bindText(16, fp); q.bindText(17, if (blob.isNotEmpty()) "gemini-embedding-2-preview" else "")
                            if (blob.isNotEmpty()) q.bindBlob(18, blob) else q.bindNull(18); q.step()
                        }
                        c.prepare("SELECT last_insert_rowid()").use { q -> if (q.step()) rid = q.getLong(0) }
                        c.prepare("INSERT INTO cognitive_fts(rowid,node_id,domaine,entites,mots_cles,liens_assoc,contenu) VALUES (?,?,?,?,?,?,?)").use { q ->
                            q.bindLong(1, rid); q.bindText(2, id); q.bindText(3, d); q.bindText(4, entites.trim()); q.bindText(5, motsCles.trim()); q.bindText(6, liensAssoc.trim()); q.bindText(7, contenu.trim()); q.step()
                        }
                        val anchor = entites.split(',', ';').map { it.trim() }.firstOrNull { it.length >= 3 } ?: d
                        val neighbors = mutableListOf<String>()
                        c.prepare("SELECT node_id FROM cognitive_nodes WHERE node_id != ? AND statut='ACTIF' AND (domaine = ? OR entites LIKE ?) ORDER BY node_rowid DESC LIMIT 4").use { q ->
                            q.bindText(1, id); q.bindText(2, d); q.bindText(3, "%$anchor%"); while (q.step()) neighbors += q.getText(0)
                        }
                        neighbors.forEach { tid ->
                            c.prepare("INSERT OR IGNORE INTO cognitive_edges(edge_id,from_id,to_id,predicate,weight,valid_from,valid_until,recorded_at) VALUES (?,?,?,?,1.0,?,'',?)").use { q ->
                                q.bindText(1, "ed_" + UUID.randomUUID().toString().take(10)); q.bindText(2, id); q.bindText(3, tid); q.bindText(4, "RELATED_TO"); q.bindText(5, nowIso); q.bindText(6, nowIso); q.step()
                            }
                        }
                        c.prepare("COMMIT").use { it.step() }
                    } catch (e: Exception) { runCatching { c.prepare("ROLLBACK").use { it.step() } }; throw e }
                }
                runCatching { pendingFile().delete() }
                pushToWorkingMemory(contenu.trim(), WorkingMemoryItemKind.RECALL, v)
                MemoryTrace(rid, id, ds, d, entites, motsCles, liensAssoc, s, v, sourceRef, contenu.trim(), memorySystem, epistemicStatus, sourceLocation)
            }
        }
    }

    private fun readNodeRow(s: androidx.sqlite.SQLiteStatement): MemoryTrace = MemoryTrace(
        rowId = s.getLong(0),
        traceId = s.getText(1),
        createdAt = s.getText(2),
        domaine = s.getText(3),
        entites = s.getText(4),
        motsCles = s.getText(5),
        liensAssoc = s.getText(6),
        statut = s.getText(7),
        valence = s.getLong(8).toInt(),
        sourceRef = s.getText(9),
        contenu = s.getText(10),
        memorySystem = s.getText(11),
        epistemicStatus = s.getText(12),
        sourceLocation = s.getText(13)
    )

    suspend fun recallRelevant(query: String, limit: Int = 8, maxChars: Int = Int.MAX_VALUE): List<MemoryTrace> = withContext(Dispatchers.IO) {
        val f = dbFile(); if (!f.exists()) return@withContext emptyList()
        val toks = query.trim().lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().split(Regex("\\s+")).map { it.replace("\"", "") }.filter { it.length >= 3 }.distinct().take(10)
        val qVec = runCatching { embedder?.invoke(query.trim()) }.getOrNull()
        if (toks.isEmpty() && (qVec == null || qVec.isEmpty())) return@withContext emptyList()

        runCatching {
            driver.open(f.absolutePath).use { c ->
                ensureSchema(c)
                val pool = linkedMapOf<String, MemoryTrace>()
                val rrfScores = linkedMapOf<String, Double>()
                val colsSql = "n.node_rowid, n.node_id, n.created_at, n.domaine, n.entites, n.mots_cles, n.liens_assoc, n.statut, n.valence, n.source_ref, n.contenu, n.memory_system, n.epistemic_status, n.source_location"

                if (toks.isNotEmpty()) {
                    val ftsSql = "SELECT $colsSql FROM cognitive_fts f JOIN cognitive_nodes n ON n.node_rowid = f.rowid WHERE n.statut = 'ACTIF' AND cognitive_fts MATCH ? ORDER BY bm25(cognitive_fts) ASC LIMIT ?"
                    var rank = 0
                    for (expr in listOf(toks.joinToString(" AND ") { "\"$it\"*" }, toks.joinToString(" OR ") { "\"$it\"*" })) {
                        if (rank >= limit * 3) break
                        runCatching {
                            c.prepare(ftsSql).use { s ->
                                s.bindText(1, expr); s.bindLong(2, (limit * 3).toLong())
                                while (s.step()) {
                                    val tr = readNodeRow(s)
                                    pool.putIfAbsent(tr.traceId, tr)
                                    rrfScores[tr.traceId] = (rrfScores[tr.traceId] ?: 0.0) + (1.0 / (40.0 + rank))
                                    rank++
                                }
                            }
                        }
                    }
                }

                if (qVec != null && qVec.isNotEmpty()) {
                    val vecHits = mutableListOf<Pair<MemoryTrace, Double>>()
                    c.prepare("SELECT $colsSql, n.embedding_blob FROM cognitive_nodes n WHERE n.statut = 'ACTIF' AND n.embedding_blob IS NOT NULL AND length(n.embedding_blob) > 0 ORDER BY CASE n.epistemic_status WHEN 'NORMATIF_FONDATEUR' THEN 0 WHEN 'METHOD_COGNITIVE' THEN 1 ELSE 2 END, n.node_rowid DESC LIMIT 2500").use { s ->
                        while (s.step()) {
                            val sim = cosine(qVec, fromBlob(s.getBlob(14)))
                            if (sim > 0.35) vecHits += readNodeRow(s) to sim
                        }
                    }
                    vecHits.sortedByDescending { it.second }.take(limit * 3).forEachIndexed { idx, (tr, sim) ->
                        pool.putIfAbsent(tr.traceId, tr)
                        rrfScores[tr.traceId] = (rrfScores[tr.traceId] ?: 0.0) + (1.2 / (40.0 + idx)) + (sim * 0.02)
                    }
                }

                val seedIds = rrfScores.entries.sortedByDescending { it.value }.take(4).map { it.key }
                if (seedIds.isNotEmpty()) {
                    val placeholders = seedIds.joinToString(",") { "?" }
                    val edgeSql = "SELECT $colsSql, e.predicate, e.weight FROM cognitive_edges e JOIN cognitive_nodes n ON (n.node_id = e.to_id OR n.node_id = e.from_id) WHERE (e.from_id IN ($placeholders) OR e.to_id IN ($placeholders)) AND (e.valid_until = '' OR e.valid_until IS NULL) AND n.statut = 'ACTIF' LIMIT ?"
                    runCatching {
                        c.prepare(edgeSql).use { s ->
                            var bIdx = 1
                            seedIds.forEach { s.bindText(bIdx++, it) }
                            seedIds.forEach { s.bindText(bIdx++, it) }
                            s.bindLong(bIdx, (limit * 2).toLong())
                            var gRank = 0
                            while (s.step()) {
                                val tr = readNodeRow(s)
                                if (tr.traceId !in seedIds) {
                                    pool.putIfAbsent(tr.traceId, tr)
                                    val w = s.getDouble(15).coerceIn(0.2, 2.0)
                                    rrfScores[tr.traceId] = (rrfScores[tr.traceId] ?: 0.0) + ((0.75 * w) / (45.0 + gRank))
                                    gRank++
                                }
                            }
                        }
                    }
                }

                pool.values.map { tr ->
                    val authMult = when {
                        tr.epistemicStatus == "NORMATIF_FONDATEUR" || tr.memorySystem == "CHARTE_ARCHITECTURE" -> 1.45
                        tr.memorySystem == "METHOD_COGNITIVE" -> 1.15
                        else -> 1.0
                    } + (tr.valence.coerceIn(1, 5) * 0.04)
                    tr to ((rrfScores[tr.traceId] ?: 0.0) * authMult)
                }.sortedByDescending { it.second }.map { it.first }.take(limit)
            }
        }.getOrDefault(emptyList())
    }

    private fun isProtectedCharter(c: SQLiteConnection, rowId: Long): Boolean {
        c.prepare("SELECT memory_system, epistemic_status FROM cognitive_nodes WHERE node_rowid=?").use { q ->
            q.bindLong(1, rowId)
            if (q.step() && (q.getText(0) == "CHARTE_ARCHITECTURE" || q.getText(1) == "NORMATIF_FONDATEUR")) return true
        }
        return false
    }

    suspend fun listAll(limit: Int = 50): List<MemoryTrace> = withContext(Dispatchers.IO) {
        val f = dbFile(); if (!f.exists()) return@withContext emptyList()
        runCatching {
            driver.open(f.absolutePath).use { c ->
                ensureSchema(c)
                buildList {
                    c.prepare("SELECT node_rowid, node_id, created_at, domaine, entites, mots_cles, liens_assoc, statut, valence, source_ref, contenu, memory_system, epistemic_status, source_location FROM cognitive_nodes WHERE statut='ACTIF' ORDER BY CASE WHEN memory_system='CHARTE_ARCHITECTURE' THEN 0 ELSE 1 END, node_rowid DESC LIMIT ?").use { q ->
                        q.bindLong(1, limit.toLong()); while (q.step()) add(readNodeRow(q))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun toggleStatus(rowId: Long): String? = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val f = dbFile(); if (!f.exists()) return@withLock null
            runCatching {
                driver.open(f.absolutePath).use { c ->
                    ensureSchema(c); if (isProtectedCharter(c, rowId)) return@use "ACTIF"
                    var st = "ACTIF"
                    c.prepare("SELECT statut FROM cognitive_nodes WHERE node_rowid=?").use { q -> q.bindLong(1, rowId); if (!q.step()) return@use null; st = q.getText(0) }
                    val nx = if (st == "ACTIF") "ABANDONNE" else "ACTIF"
                    c.prepare("UPDATE cognitive_nodes SET statut=? WHERE node_rowid=?").use { q -> q.bindText(1, nx); q.bindLong(2, rowId); q.step() }; nx
                }
            }.getOrNull()
        }
    }

    suspend fun deleteTrace(rowId: Long) = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val f = dbFile()
            if (f.exists()) runCatching {
                driver.open(f.absolutePath).use { c ->
                    ensureSchema(c); if (isProtectedCharter(c, rowId)) return@use
                    c.prepare("DELETE FROM cognitive_fts WHERE rowid=?").use { q -> q.bindLong(1, rowId); q.step() }
                    c.prepare("DELETE FROM cognitive_nodes WHERE node_rowid=?").use { q -> q.bindLong(1, rowId); q.step() }
                }
            }
        }
    }

    suspend fun updateTraceContent(rowId: Long, newC: String): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val f = dbFile(); if (!f.exists() || newC.isBlank()) return@withLock false
            runCatching {
                driver.open(f.absolutePath).use { c ->
                    ensureSchema(c); if (isProtectedCharter(c, rowId)) return@use false
                    c.prepare("UPDATE cognitive_nodes SET contenu=? WHERE node_rowid=?").use { q -> q.bindText(1, newC.trim()); q.bindLong(2, rowId); q.step() }
                    c.prepare("UPDATE cognitive_fts SET contenu=? WHERE rowid=?").use { q -> q.bindText(1, newC.trim()); q.bindLong(2, rowId); q.step() }; true
                }
            }.getOrDefault(false)
        }
    }

    suspend fun archiveTrace(rowId: Long): Boolean = withContext(Dispatchers.IO) {
        dbMutex.withLock {
            val f = dbFile(); if (!f.exists()) return@withLock false
            runCatching {
                driver.open(f.absolutePath).use { c ->
                    ensureSchema(c); if (isProtectedCharter(c, rowId)) return@use false
                    c.prepare("UPDATE cognitive_nodes SET statut='ABANDONNE' WHERE node_rowid=?").use { q -> q.bindLong(1, rowId); q.step() }; true
                }
            }.getOrDefault(false)
        }
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) {
        val f = dbFile(); if (!f.exists()) return@withContext 0
        runCatching { driver.open(f.absolutePath).use { c -> ensureSchema(c); c.prepare("SELECT COUNT(*) FROM cognitive_nodes WHERE statut='ACTIF'").use { q -> if (q.step()) q.getLong(0).toInt() else 0 } } }.getOrDefault(0)
    }

    fun formatForPrompt(traces: List<MemoryTrace>, maxChars: Int): String {
        val wm = runCatching { workingMemory.snapshot(Instant.now()) }.getOrDefault(emptyList())
        if (traces.isEmpty() && wm.isEmpty()) return ""
        return buildString {
            if (wm.isNotEmpty()) {
                append("=== MEMOIRE DE TRAVAIL (Baddeley) ===\n")
                wm.take(5).forEach { append("- [${it.subsystem.name}] ${it.content}\n") }
            }
            if (traces.isNotEmpty()) {
                append("=== CERVEAU HYBRIDE CANONIQUE (Charte + Moteur Pensée + Graphe Loterre + Vecteurs) ===\n")
                traces.forEach { t ->
                    val locTag = if (t.sourceLocation.isNotBlank()) " | ${t.sourceLocation}" else ""
                    append("- [${t.memorySystem} / ${t.epistemicStatus}] (${t.sourceRef}$locTag) : ${t.contenu}\n")
                }
            }
        }.let { if (maxChars == Int.MAX_VALUE) it else it.take(maxChars) }
    }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        if (a.size != b.size || a.isEmpty()) return 0.0
        var d = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { val x = a[i].toDouble(); val y = b[i].toDouble(); d += x * y; na += x * x; nb += y * y }
        return if (na == 0.0 || nb == 0.0) 0.0 else d / (kotlin.math.sqrt(na) * kotlin.math.sqrt(nb))
    }
}
