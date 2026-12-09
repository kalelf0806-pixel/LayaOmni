package com.bennoura.laya.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.bennoura.laya.core.storage.StorageGuard
import com.bennoura.laya.core.storage.LayaLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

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
    val contenu: String
)

class CognitiveMemoryVault(
    private val storageGuard: StorageGuard,
    private val db: LayaDatabase? = null,
    private val logger: LayaLogger? = null,
    var embedder: (suspend (String) -> FloatArray?)? = null
) {
    private val driver = BundledSQLiteDriver()
    private fun dbFile(): File = File(storageGuard.memoireDir, "cognitive_memory.db")
    private fun journalFile(): File = File(storageGuard.memoireDir, "memoire_journal.md")
    private val stopWords = setOf("les", "des", "une", "dans", "pour", "avec", "sans", "sur", "par", "est", "sont", "que", "qui", "quoi", "quel", "quelle", "comment", "pourquoi", "mais", "donc", "car", "this", "that", "with", "from", "have", "what")
    private fun ensureSchema(conn: SQLiteConnection) {
        conn.prepare(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS memory_fts USING fts5(
                trace_id,
                created_at,
                domaine,
                entites,
                mots_cles,
                liens_assoc,
                statut,
                valence,
                source_ref,
                contenu,
                tokenize='unicode61'
            )
            """.trimIndent()
        ).use { it.step() }
    }

    suspend fun addTrace(
        domaine: String,
        entites: String,
        motsCles: String,
        liensAssoc: String,
        statut: String,
        valence: Int,
        sourceRef: String,
        contenu: String
    ): Result<MemoryTrace> = withContext(Dispatchers.IO) {
        runCatching {
            val id = UUID.randomUUID().toString().take(10)
            val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.FRANCE).format(Date())
            val cleanStatut = statut.trim().uppercase().ifBlank { "ACTIF" }
            val cleanVal = valence.coerceIn(1, 5)
            driver.open(dbFile().absolutePath).use { conn ->
                ensureSchema(conn)
                conn.prepare(
                    """
                    INSERT INTO memory_fts(trace_id, created_at, domaine, entites, mots_cles, liens_assoc, statut, valence, source_ref, contenu)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent()
                ).use { st ->
                    st.bindText(1, id)
                    st.bindText(2, nowStr)
                    st.bindText(3, domaine.trim().ifBlank { "Général" })
                    st.bindText(4, entites.trim())
                    st.bindText(5, motsCles.trim())
                    st.bindText(6, liensAssoc.trim())
                    st.bindText(7, cleanStatut)
                    st.bindText(8, cleanVal.toString())
                    st.bindText(9, sourceRef.trim())
                    st.bindText(10, contenu.trim())
                    st.step()
                }
            }
            val trace = MemoryTrace(0L, id, nowStr, domaine, entites, motsCles, liensAssoc, cleanStatut, cleanVal, sourceRef, contenu)
            appendToJournal(trace)
            trace
        }
    }

    suspend fun recallRelevant(query: String, limit: Int = 3, maxChars: Int = 900): List<MemoryTrace> = withContext(Dispatchers.IO) {
        val file = dbFile()
        if (!file.exists()) return@withContext emptyList()
        val tokens = query.trim().lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in stopWords }
            .distinct()
            .take(8)
        if (tokens.isEmpty()) return@withContext emptyList()

        runCatching {
            driver.open(file.absolutePath).use { conn ->
                ensureSchema(conn)
                val ftsAnd = tokens.joinToString(" AND ") { "$it*" }
                val ftsOr = tokens.joinToString(" OR ") { "$it*" }
                val out = linkedMapOf<Long, MemoryTrace>()

                val sql = """
                    SELECT rowid, trace_id, created_at, domaine, entites, mots_cles, liens_assoc, statut, valence, source_ref, contenu
                    FROM memory_fts
                    WHERE memory_fts MATCH ?
                    ORDER BY CASE WHEN statut = 'ACTIF' THEN 0 ELSE 1 END, bm25(memory_fts) ASC
                    LIMIT ?
                """.trimIndent()

                for (expr in listOf(ftsAnd, ftsOr)) {
                    if (out.size >= limit) break
                    runCatching {
                        conn.prepare(sql).use { st ->
                            st.bindText(1, expr)
                            st.bindLong(2, limit.toLong())
                            while (st.step()) {
                                val rid = st.getLong(0)
                                if (rid !in out) {
                                    out[rid] = MemoryTrace(
                                        rowId = rid,
                                        traceId = st.getText(1),
                                        createdAt = st.getText(2),
                                        domaine = st.getText(3),
                                        entites = st.getText(4),
                                        motsCles = st.getText(5),
                                        liensAssoc = st.getText(6),
                                        statut = st.getText(7),
                                        valence = st.getText(8).toIntOrNull() ?: 3,
                                        sourceRef = st.getText(9),
                                        contenu = st.getText(10)
                                    )
                                }
                            }
                        }
                    }
                }

                // Respect strict de la fenetre maximale de caracteres
                val selected = mutableListOf<MemoryTrace>()
                var used = 0
                for (tr in out.values) {
                    val cost = tr.contenu.length + tr.domaine.length + tr.entites.length + 40
                    if (maxChars == Int.MAX_VALUE || selected.isEmpty() || used + cost <= maxChars) {
                        selected += tr
                        used += cost
                    }
                }
                selected
            }
        }.getOrDefault(emptyList())
    }

    suspend fun listAll(limit: Int = 40): List<MemoryTrace> = withContext(Dispatchers.IO) {
        val file = dbFile()
        if (!file.exists()) return@withContext emptyList()
        runCatching {
            driver.open(file.absolutePath).use { conn ->
                ensureSchema(conn)
                buildList {
                    conn.prepare(
                        "SELECT rowid, trace_id, created_at, domaine, entites, mots_cles, liens_assoc, statut, valence, source_ref, contenu FROM memory_fts ORDER BY rowid DESC LIMIT ?"
                    ).use { st ->
                        st.bindLong(1, limit.toLong())
                        while (st.step()) {
                            add(
                                MemoryTrace(
                                    rowId = st.getLong(0),
                                    traceId = st.getText(1),
                                    createdAt = st.getText(2),
                                    domaine = st.getText(3),
                                    entites = st.getText(4),
                                    motsCles = st.getText(5),
                                    liensAssoc = st.getText(6),
                                    statut = st.getText(7),
                                    valence = st.getText(8).toIntOrNull() ?: 3,
                                    sourceRef = st.getText(9),
                                    contenu = st.getText(10)
                                )
                            )
                        }
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    suspend fun toggleStatus(rowId: Long): String? = withContext(Dispatchers.IO) {
        val file = dbFile()
        if (!file.exists()) return@withContext null
        runCatching {
            driver.open(file.absolutePath).use { conn ->
                ensureSchema(conn)
                var curStat = "ACTIF"
                var dom = ""; var cont = ""
                conn.prepare("SELECT statut, domaine, contenu FROM memory_fts WHERE rowid = ?").use { st ->
                    st.bindLong(1, rowId)
                    if (!st.step()) return@withContext null
                    curStat = st.getText(0); dom = st.getText(1); cont = st.getText(2)
                }
                val nextStat = if (curStat.uppercase() == "ACTIF") "ABANDONNÉ" else "ACTIF"
                conn.prepare("UPDATE memory_fts SET statut = ? WHERE rowid = ?").use { st ->
                    st.bindText(1, nextStat); st.bindLong(2, rowId); st.step()
                }
                val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.FRANCE).format(Date())
                val jf = journalFile()
                if (jf.exists()) {
                    jf.appendText("- **$nowStr** [STATUT MIS À JOUR → $nextStat] `[$dom]` : ${cont.take(120)}\n\n", Charsets.UTF_8)
                }
                nextStat
            }
        }.getOrNull()
    }

    /**
     * ÉTAPE 4 — Suppression synchronisée avec `memoire_journal.md`.
     * Avant, la ligne disparaissait de la base FTS sans laisser aucune
     * trace dans le journal : base et journal divergeaient silencieusement.
     * Désormais la suppression est consignée dans le journal (entrée
     * `[SUPPRIMÉ]` avec l'identifiant, le domaine et un extrait du
     * contenu), comme le changement de statut de [toggleStatus].
     * Le journal reste un historique en ajout seul : on n'y réécrit pas
     * le passé, on y ajoute la suppression.
     */
    suspend fun deleteTrace(rowId: Long): Unit = withContext(Dispatchers.IO) {
        val file = dbFile()
        if (!file.exists()) return@withContext
        runCatching {
            var traceId = ""; var dom = ""; var cont = ""
            driver.open(file.absolutePath).use { conn ->
                ensureSchema(conn)
                conn.prepare("SELECT trace_id, domaine, contenu FROM memory_fts WHERE rowid = ?").use { st ->
                    st.bindLong(1, rowId)
                    if (st.step()) {
                        traceId = st.getText(0); dom = st.getText(1); cont = st.getText(2)
                    } else {
                        return@withContext
                    }
                }
                conn.prepare("DELETE FROM memory_fts WHERE rowid = ?").use { st ->
                    st.bindLong(1, rowId)
                    st.step()
                }
            }
            val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.FRANCE).format(Date())
            val jf = journalFile()
            runCatching {
                if (!jf.exists()) jf.writeText("# Journal Mémoire Cognitive LayaOmni\n\n", Charsets.UTF_8)
                jf.appendText(
                    "- **$nowStr** [SUPPRIMÉ] `[$dom]` (trace $traceId) : ${cont.take(120)}\n\n",
                    Charsets.UTF_8
                )
            }
        }
    }

    /**
     * Primitives d'agent autonome (style Letta / MemGPT) — la mémoire
     * peut être éditée par le cerveau lui-même, jamais en silence :
     * chaque mise à jour / archivage est consigné dans le journal
     * (historique en ajout seul), comme la suppression et le changement
     * de statut. Ces méthodes sont exposées au modèle via les skills
     * natifs `memory_update` et `memory_consolidate`.
     */
    suspend fun updateTraceContent(rowId: Long, newContent: String): Boolean = withContext(Dispatchers.IO) {
        val file = dbFile()
        if (!file.exists() || newContent.isBlank()) return@withContext false
        runCatching {
            var dom = ""; var old = ""
            driver.open(file.absolutePath).use { conn ->
                ensureSchema(conn)
                conn.prepare("SELECT domaine, contenu FROM memory_fts WHERE rowid = ?").use { st ->
                    st.bindLong(1, rowId)
                    if (!st.step()) return@withContext false
                    dom = st.getText(0); old = st.getText(1)
                }
                conn.prepare("UPDATE memory_fts SET contenu = ? WHERE rowid = ?").use { st ->
                    st.bindText(1, newContent.trim()); st.bindLong(2, rowId); st.step()
                }
            }
            val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.FRANCE).format(Date())
            val jf = journalFile()
            runCatching {
                if (!jf.exists()) jf.writeText("# Journal Mémoire Cognitive LayaOmni\n\n", Charsets.UTF_8)
                jf.appendText(
                    "- **$nowStr** [MIS À JOUR] `[$dom]` (rowid $rowId) : ${old.take(80)} → ${newContent.trim().take(120)}\n\n",
                    Charsets.UTF_8
                )
            }
            true
        }.getOrDefault(false)
    }

    /** Archive une trace (statut ABANDONNÉ) avec entrée de journal. */
    suspend fun archiveTrace(rowId: Long): Boolean = withContext(Dispatchers.IO) {
        val file = dbFile()
        if (!file.exists()) return@withContext false
        runCatching {
            var dom = ""; var cont = ""
            driver.open(file.absolutePath).use { conn ->
                ensureSchema(conn)
                conn.prepare("SELECT domaine, contenu FROM memory_fts WHERE rowid = ?").use { st ->
                    st.bindLong(1, rowId)
                    if (!st.step()) return@withContext false
                    dom = st.getText(0); cont = st.getText(1)
                }
                conn.prepare("UPDATE memory_fts SET statut = 'ABANDONNÉ' WHERE rowid = ?").use { st ->
                    st.bindLong(1, rowId); st.step()
                }
            }
            val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.FRANCE).format(Date())
            val jf = journalFile()
            runCatching {
                if (!jf.exists()) jf.writeText("# Journal Mémoire Cognitive LayaOmni\n\n", Charsets.UTF_8)
                jf.appendText(
                    "- **$nowStr** [ARCHIVÉ] `[$dom]` (rowid $rowId) : ${cont.take(120)}\n\n",
                    Charsets.UTF_8
                )
            }
            true
        }.getOrDefault(false)
    }

    suspend fun count(): Int = withContext(Dispatchers.IO) {
        val file = dbFile()
        if (!file.exists()) return@withContext 0
        runCatching {
            driver.open(file.absolutePath).use { conn ->
                ensureSchema(conn)
                conn.prepare("SELECT COUNT(*) FROM memory_fts").use { st ->
                    if (st.step()) st.getLong(0).toInt() else 0
                }
            }
        }.getOrDefault(0)
    }

    // ZÉRO mot-clé (2026-12-09) : `isExplicitRecallQuery` est supprimé.
    // Le besoin de mémoire (NEEDS_MEMORY) est décidé par le sens de la
    // phrase, en Passe 1 sémantique (Gemma Decision / Gemini Decision).
    // Le rappel lui-même reste une recherche FTS5/BM25 sur le contenu.

    fun formatForPrompt(traces: List<MemoryTrace>, maxChars: Int): String {
        if (traces.isEmpty()) return ""
        return buildString {
            append("=== MÉMOIRE COGNITIVE (Sujets ciblés uniquement) ===\n")
            for (t in traces) {
                val badge = if (t.statut == "ABANDONNÉ") "[STATUT : OPTION ABANDONNÉE]" else "[ACTIF]"
                append("• $badge (${t.createdAt} | ${t.domaine} | Entités: ${t.entites}) : ${t.contenu}")
                if (t.sourceRef.isNotBlank()) append(" [Source: ${t.sourceRef}]")
                append('\n')
            }
        }.let { if (maxChars == Int.MAX_VALUE) it else it.take(maxChars) }
    }

    private fun appendToJournal(t: MemoryTrace) {
        runCatching {
            val jf = journalFile()
            if (!jf.exists()) jf.writeText("# Journal Mémoire Cognitive LayaOmni\n\n", Charsets.UTF_8)
            val badge = if (t.statut == "ABANDONNÉ") "[STATUT : OPTION ABANDONNÉE]" else "[ACTIF]"
            val entry = "- **${t.createdAt}** $badge `[${t.domaine}]` **Entités**: ${t.entites} | **Mots-clés**: ${t.motsCles} | **Liens**: ${t.liensAssoc} | **Source**: ${t.sourceRef}\n  > ${t.contenu}\n\n"
            jf.appendText(entry, Charsets.UTF_8)
        }
    }
}
