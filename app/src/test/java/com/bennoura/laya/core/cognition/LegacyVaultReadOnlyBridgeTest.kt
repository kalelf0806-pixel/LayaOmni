package com.bennoura.laya.core.cognition

import com.bennoura.laya.cognition.LegacyMemoryTraceInput
import com.bennoura.laya.cognition.LegacyMemoryTraceMapper
import com.bennoura.laya.cognition.LegacyVaultComparativeEvaluator
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.sql.DriverManager
import java.time.ZoneId
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LegacyVaultReadOnlyBridgeTest {
    @Test
    fun comparisonReadsMemoryFtsWithoutChangingDatabaseJournalEmbeddingsOrTimestamps() {
        Class.forName("org.sqlite.JDBC")
        val directory = Files.createTempDirectory("legacy-read-only").toFile()
        val database = File(directory, "laya_memory_fts.db")
        val journal = File(directory, "memoire_journal.md").apply { writeText("historical journal\n") }
        val embeddings = File(directory, "embeddings.jsonl").apply { writeText("{\"traceId\":\"old\",\"vector\":[1.0]}\n") }

        DriverManager.getConnection("jdbc:sqlite:${database.absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """CREATE VIRTUAL TABLE memory_fts USING fts5(
                        trace_id, created_at, domaine, entites, mots_cles, liens_assoc,
                        statut, valence, source_ref, contenu
                    )"""
                )
            }
            connection.prepareStatement(
                """INSERT INTO memory_fts(
                    trace_id, created_at, domaine, entites, mots_cles, liens_assoc,
                    statut, valence, source_ref, contenu
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"""
            ).use { statement ->
                listOf(
                    "legacy-001", "2026-12-11 12:00", "robotique", "moteur;capteur",
                    "surchauffe", "", "ACTIF", "4", "legacy://manual/1",
                    "Le moteur présente une surchauffe."
                ).forEachIndexed { index, value -> statement.setString(index + 1, value) }
                statement.executeUpdate()
            }
        }

        val watched = listOf(database, journal, embeddings)
        val bytesBefore = watched.map(::sha256)
        val timestampsBefore: List<FileTime> = watched.map { Files.getLastModifiedTime(it.toPath()) }

        val jdbcReadOnlyReader = LegacyMemoryFtsReadOnlyRowReader { file, limit ->
            DriverManager.getConnection("jdbc:sqlite:file:${file.absolutePath}?mode=ro").use { connection ->
                connection.prepareStatement(
                    """SELECT rowid, COALESCE(trace_id, ''), COALESCE(created_at, ''),
                        COALESCE(domaine, ''), COALESCE(entites, ''), COALESCE(mots_cles, ''),
                        COALESCE(liens_assoc, ''), COALESCE(statut, ''), COALESCE(valence, '3'),
                        COALESCE(source_ref, ''), COALESCE(contenu, '')
                       FROM memory_fts ORDER BY rowid ASC LIMIT ?""".trimIndent()
                ).use { statement ->
                    statement.setInt(1, limit)
                    statement.executeQuery().use { result ->
                        buildList {
                            while (result.next()) {
                                add(
                                    LegacyMemoryTraceInput(
                                        rowId = result.getLong(1),
                                        traceId = result.getString(2),
                                        createdAt = result.getString(3),
                                        domaine = result.getString(4),
                                        entites = result.getString(5),
                                        motsCles = result.getString(6),
                                        liensAssoc = result.getString(7),
                                        statut = result.getString(8),
                                        valence = result.getString(9).toIntOrNull() ?: 3,
                                        sourceRef = result.getString(10),
                                        contenu = result.getString(11)
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        val zone = ZoneId.of("Europe/Paris")
        val bridge = LegacyVaultReadOnlyBridge(
            zone,
            LegacyVaultComparativeEvaluator(LegacyMemoryTraceMapper(zone)),
            jdbcReadOnlyReader
        )
        val report = bridge.evaluate(database, journal, embeddings)

        assertEquals(1, report.tracesRead)
        assertEquals(1, report.claimsProjected)
        assertEquals("legacy-001", report.traceResults.single().legacyTraceId)
        assertTrue(report.allCanonicalChecksLossless)
        assertEquals(bytesBefore, watched.map(::sha256))
        assertEquals(timestampsBefore, watched.map { Files.getLastModifiedTime(it.toPath()) })
        assertTrue(journal.readText().contains("historical journal"))
        assertTrue(embeddings.readText().contains("old"))
        assertFalse(File(directory, "cognitive_memory.db").exists())
    }

    private fun sha256(file: File): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.readBytes()))
}
