package com.bennoura.laya.core.cognition

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import com.bennoura.laya.cognition.LegacyComparativeAuditReport
import com.bennoura.laya.cognition.LegacyMemoryTraceInput
import com.bennoura.laya.cognition.LegacyMemoryTraceMapper
import com.bennoura.laya.cognition.LegacyVaultReadOnlyBridgeConfig
import com.bennoura.laya.cognition.LegacyVaultComparativeEvaluator
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.ZoneId

/**
 * Strictly read-only comparative adapter for the historical memory_fts table.
 *
 * It opens the already-existing database using SQLITE_OPEN_READONLY, executes only a
 * SELECT, and deliberately does not instantiate CognitiveMemoryVault or call its
 * ensureLegacyDbMigrated()/ensureSchema() paths. Journal and embedding files are
 * observed only through read-only fingerprints and are never opened for writing.
 */
public fun interface LegacyMemoryFtsReadOnlyRowReader {
    public fun read(databaseFile: File, limit: Int): List<LegacyMemoryTraceInput>
}

private class BundledLegacyMemoryFtsReadOnlyRowReader : LegacyMemoryFtsReadOnlyRowReader {
    private val driver: BundledSQLiteDriver = BundledSQLiteDriver()

    override fun read(databaseFile: File, limit: Int): List<LegacyMemoryTraceInput> =
        driver.open(databaseFile.absolutePath, SQLITE_OPEN_READONLY).use { connection ->
            connection.prepare(
                """SELECT rowid, COALESCE(trace_id, ''), COALESCE(created_at, ''),
                    COALESCE(domaine, ''), COALESCE(entites, ''), COALESCE(mots_cles, ''),
                    COALESCE(liens_assoc, ''), COALESCE(statut, ''), COALESCE(valence, '3'),
                    COALESCE(source_ref, ''), COALESCE(contenu, '')
                   FROM memory_fts ORDER BY rowid ASC LIMIT ?""".trimIndent()
            ).use { statement ->
                statement.bindLong(1, limit.toLong())
                buildList {
                    while (statement.step()) {
                        add(
                            LegacyMemoryTraceInput(
                                rowId = statement.getLong(0),
                                traceId = statement.getText(1),
                                createdAt = statement.getText(2),
                                domaine = statement.getText(3),
                                entites = statement.getText(4),
                                motsCles = statement.getText(5),
                                liensAssoc = statement.getText(6),
                                statut = statement.getText(7),
                                valence = statement.getText(8).toIntOrNull() ?: 3,
                                sourceRef = statement.getText(9),
                                contenu = statement.getText(10)
                            )
                        )
                    }
                }
            }
        }
}

public class LegacyVaultReadOnlyBridge(
    private val zoneId: ZoneId,
    private val config: LegacyVaultReadOnlyBridgeConfig = LegacyVaultReadOnlyBridgeConfig(),
    private val evaluator: LegacyVaultComparativeEvaluator = LegacyVaultComparativeEvaluator(
        LegacyMemoryTraceMapper(zoneId)
    ),
    private val rowReader: LegacyMemoryFtsReadOnlyRowReader = BundledLegacyMemoryFtsReadOnlyRowReader()
) {

    public fun evaluate(
        databaseFile: File,
        journalFile: File,
        embeddingsFile: File,
        limit: Int = config.maximumRows
    ): LegacyComparativeAuditReport {
        require(limit in 1..config.maximumRows) {
            "Legacy comparison row limit exceeds the configured maximum of " + config.maximumRows
        }
        require(databaseFile.isFile && databaseFile.canRead()) {
            "The existing legacy database must already exist and be readable"
        }
        val before = listOf(databaseFile, journalFile, embeddingsFile).associateWith(::fingerprint)
        val rows = rowReader.read(databaseFile, limit)
        val report = evaluator.evaluate(rows)
        val after = listOf(databaseFile, journalFile, embeddingsFile).associateWith(::fingerprint)
        check(before == after) {
            "Read-only comparison detected an unexpected change to a legacy database or sidecar file"
        }
        return report
    }

    private fun fingerprint(file: File): String? {
        if (!file.exists()) return null
        require(file.isFile) { "Legacy source path is not a regular file" }
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file.toPath()).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { byte ->
            val value = byte.toInt() and 0xff
            HEX_DIGITS[value ushr 4].toString() + HEX_DIGITS[value and 0x0f]
        }
    }

    private companion object {
        const val HEX_DIGITS: String = "0123456789abcdef"
    }
}
