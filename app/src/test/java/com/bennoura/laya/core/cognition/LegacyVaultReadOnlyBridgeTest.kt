package com.bennoura.laya.core.cognition

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.bennoura.laya.cognition.LegacyMemoryTraceMapper
import com.bennoura.laya.cognition.LegacyVaultComparativeEvaluator
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.ZoneId
import java.util.HexFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LegacyVaultReadOnlyBridgeTest {
    @Test
    fun comparisonReadsMemoryFtsWithoutChangingDatabaseJournalEmbeddingsOrTimestamps() {
        val directory = Files.createTempDirectory("legacy-read-only").toFile()
        val database = File(directory, "laya_memory_fts.db")
        val journal = File(directory, "memoire_journal.md").apply { writeText("historical journal\n") }
        val embeddings = File(directory, "embeddings.jsonl").apply { writeText("{\"traceId\":\"old\",\"vector\":[1.0]}\n") }

        BundledSQLiteDriver().open(database.absolutePath).use { connection ->
            connection.prepare(
                """CREATE VIRTUAL TABLE memory_fts USING fts5(
                    trace_id, created_at, domaine, entites, mots_cles, liens_assoc,
                    statut, valence, source_ref, contenu
                )""".trimIndent()
            ).use { it.step() }
            connection.prepare(
                """INSERT INTO memory_fts(
                    trace_id, created_at, domaine, entites, mots_cles, liens_assoc,
                    statut, valence, source_ref, contenu
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""".trimIndent()
            ).use { statement ->
                statement.bindText(1, "legacy-001")
                statement.bindText(2, "2026-12-11 12:00")
                statement.bindText(3, "robotique")
                statement.bindText(4, "moteur;capteur")
                statement.bindText(5, "surchauffe")
                statement.bindText(6, "")
                statement.bindText(7, "ACTIF")
                statement.bindText(8, "4")
                statement.bindText(9, "legacy://manual/1")
                statement.bindText(10, "Le moteur présente une surchauffe.")
                statement.step()
            }
        }

        val watched = listOf(database, journal, embeddings)
        val bytesBefore = watched.map(::sha256)
        val timestampsBefore: List<FileTime> = watched.map { Files.getLastModifiedTime(it.toPath()) }

        val bridge = LegacyVaultReadOnlyBridge(
            ZoneId.of("Europe/Paris"),
            LegacyVaultComparativeEvaluator(LegacyMemoryTraceMapper(ZoneId.of("Europe/Paris")))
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
