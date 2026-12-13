package com.bennoura.laya.cognition

import java.nio.file.Files
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileBackedCognitiveCanonicalStoreTest {
    private val now = Instant.parse("2026-12-11T12:00:00Z")
    private val codec = CanonicalCognitiveCodecs.forClaim()

    private fun registry() = CanonicalCodecRegistry().register(codec) { it.id }
    private fun claim(statement: String) = CognitiveClaim(
        statement = statement, domain = "test", status = EpistemicStatus.HYPOTHESIS,
        evidence = emptyList(), recordedAt = now
    )

    @Test
    fun durableStoreSurvivesReconstructionAndRestoresVerifiedBackup() {
        val dir = Files.createTempDirectory("laya-canonical-store")
        val path = dir.resolve("canonical.store")
        val access = CanonicalStoreAccessController { }
        val value = claim("durable synthetic record")
        val first = FileBackedCognitiveCanonicalStore(path, registry(), access)
        first.transaction { put(value.id, codec, value) }

        val reopened = FileBackedCognitiveCanonicalStore(path, registry(), access)
        assertEquals(value, reopened.read(value.id, codec))
        val backup = reopened.exportBackup(now.plusSeconds(1))

        val restoredPath = dir.resolve("restored.store")
        val restored = FileBackedCognitiveCanonicalStore(restoredPath, registry(), access)
        restored.restoreBackup(backup)
        assertEquals(value, FileBackedCognitiveCanonicalStore(restoredPath, registry(), access).read(value.id, codec))
    }

    @Test
    fun independentStoreInstancesRefreshBeforeCommittingTransactions() {
        val directory = Files.createTempDirectory("laya-canonical-shared")
        val path = directory.resolve("shared.store")
        val access = CanonicalStoreAccessController { }
        val first = FileBackedCognitiveCanonicalStore(path, registry(), access)
        val second = FileBackedCognitiveCanonicalStore(path, registry(), access)
        val firstValue = claim("first writer")
        val secondValue = claim("second writer")

        first.transaction { put(firstValue.id, codec, firstValue) }
        second.transaction { put(secondValue.id, codec, secondValue) }

        val reopened = FileBackedCognitiveCanonicalStore(path, registry(), access)
        assertEquals(firstValue, reopened.read(firstValue.id, codec))
        assertEquals(secondValue, reopened.read(secondValue.id, codec))
    }

    @Test
    fun diskCorruptionIsDetectedOnStartupAndNeverSilentlyResets() {
        val dir = Files.createTempDirectory("laya-canonical-corrupt")
        val path = dir.resolve("canonical.store")
        val value = claim("corruption target")
        FileBackedCognitiveCanonicalStore(path, registry(), CanonicalStoreAccessController { })
            .transaction { put(value.id, codec, value) }
        val bytes = Files.readAllBytes(path)
        bytes[bytes.lastIndex - 1] = (bytes[bytes.lastIndex - 1].toInt() xor 0x01).toByte()
        Files.write(path, bytes)
        assertFailsWith<CanonicalStoreIntegrityException> {
            FileBackedCognitiveCanonicalStore(path, registry(), CanonicalStoreAccessController { })
        }
    }

    @Test
    fun failedTransactionLeavesPreviousDurableSnapshotUntouched() {
        val dir = Files.createTempDirectory("laya-canonical-rollback")
        val path = dir.resolve("canonical.store")
        val access = CanonicalStoreAccessController { }
        val value = claim("committed")
        val store = FileBackedCognitiveCanonicalStore(path, registry(), access)
        store.transaction { put(value.id, codec, value) }
        assertFailsWith<IllegalStateException> {
            store.transaction {
                val uncommitted = claim("not committed")
                put(uncommitted.id, codec, uncommitted)
                error("injected failure")
            }
        }
        val reopened = FileBackedCognitiveCanonicalStore(path, registry(), access)
        assertEquals(value, reopened.read(value.id, codec))
        assertEquals(1, reopened.exportBackup(now).records.size)
    }


    @Test
    fun corruptBackupIsRejectedWithoutReplacingExistingDurableRecords() {
        val directory = Files.createTempDirectory("laya-canonical-backup-corrupt")
        val access = CanonicalStoreAccessController { }
        val source = FileBackedCognitiveCanonicalStore(directory.resolve("source.store"), registry(), access)
        val original = claim("backup original")
        source.transaction { put(original.id, codec, original) }
        val backup = source.exportBackup(now)

        val targetPath = directory.resolve("target.store")
        val target = FileBackedCognitiveCanonicalStore(targetPath, registry(), access)
        val retained = claim("must survive rejected restore")
        target.transaction { put(retained.id, codec, retained) }
        val key = CanonicalRecordKey(codec.objectType, original.id)
        val altered = backup.corruptedCopy(key, backup.records.getValue(key).replace("backup original", "tampered"))
        assertFailsWith<CanonicalStoreIntegrityException> { target.restoreBackup(altered) }
        val reopened = FileBackedCognitiveCanonicalStore(targetPath, registry(), access)
        assertEquals(retained, reopened.read(retained.id, codec))
        assertNull(reopened.read(original.id, codec))
    }

    @Test
    fun durableFormatSupportsCanonicalRecordsLargerThanUtfDataOutputLimit() {
        val directory = Files.createTempDirectory("laya-canonical-large")
        val path = directory.resolve("large.store")
        val value = claim("x".repeat(90_000))
        FileBackedCognitiveCanonicalStore(path, registry(), CanonicalStoreAccessController { })
            .transaction { put(value.id, codec, value) }
        assertEquals(
            value,
            FileBackedCognitiveCanonicalStore(path, registry(), CanonicalStoreAccessController { })
                .read(value.id, codec)
        )
    }



    @Test
    fun backupFileCanBeRestoredAndCorruptBackupFileCannotReplaceLiveState() {
        val directory = Files.createTempDirectory("laya-canonical-backup-file")
        val access = CanonicalStoreAccessController { }
        val sourcePath = directory.resolve("source.store")
        val backupPath = directory.resolve("backup.snapshot")
        val source = FileBackedCognitiveCanonicalStore(sourcePath, registry(), access)
        val archived = claim("durable backup content")
        source.transaction { put(archived.id, codec, archived) }
        source.exportBackupTo(backupPath, now)

        val targetPath = directory.resolve("target.store")
        val target = FileBackedCognitiveCanonicalStore(targetPath, registry(), access)
        val retained = claim("retain after bad backup")
        target.transaction { put(retained.id, codec, retained) }
        target.restoreBackupFrom(backupPath)
        assertEquals(archived, FileBackedCognitiveCanonicalStore(targetPath, registry(), access).read(archived.id, codec))

        val validBytes = Files.readAllBytes(backupPath)
        val corrupted = validBytes.copyOf().also { bytes ->
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0x01).toByte()
        }
        Files.write(backupPath, corrupted)
        assertFailsWith<CanonicalStoreIntegrityException> { target.restoreBackupFrom(backupPath) }
        val reopened = FileBackedCognitiveCanonicalStore(targetPath, registry(), access)
        assertEquals(archived, reopened.read(archived.id, codec))
        assertNull(reopened.read(retained.id, codec))
    }

    @Test
    fun anonymousErasureAuditAndProjectionInvalidationsSurviveRestartWithoutPayloadLeakage() {
        val directory = Files.createTempDirectory("laya-canonical-erasure")
        val path = directory.resolve("canonical.store")
        val access = CanonicalStoreAccessController { }
        val store = FileBackedCognitiveCanonicalStore(path, registry(), access)
        val sensitive = claim("PRIVATE CONTENT MUST BE ERASED")
        store.transaction { put(sensitive.id, codec, sensitive) }
        store.transaction {
            erase(
                subjectId = sensitive.id,
                ownedRecordIds = emptySet(),
                erasedAt = now.plusSeconds(10),
                reason = CanonicalErasureReason.USER_REQUEST
            )
        }

        val reopened = FileBackedCognitiveCanonicalStore(path, registry(), access)
        val backup = reopened.exportBackup(now.plusSeconds(11))
        assertTrue(backup.records.isEmpty())
        assertTrue(backup.invalidations.any { it.subjectId == sensitive.id })
        assertEquals(1, backup.auditEntries.size)
        assertEquals(CanonicalErasureReason.USER_REQUEST, backup.auditEntries.single().reason)
        assertFalse(backup.auditEntries.toString().contains("PRIVATE CONTENT"))
        assertFalse(backup.toString().contains("PRIVATE CONTENT"))
    }

    @Test
    fun deniedWriteDoesNotCreateOrChangeDurableStore() {
        val dir = Files.createTempDirectory("laya-canonical-denied")
        val path = dir.resolve("canonical.store")
        val store = FileBackedCognitiveCanonicalStore(path, registry(), CanonicalStoreAccessController { action ->
            if (action == CanonicalStoreAction.WRITE) throw SecurityException("denied")
        })
        val value = claim("denied")
        assertFailsWith<SecurityException> { store.transaction { put(value.id, codec, value) } }
        assertTrue(!Files.exists(path))
        assertNull(store.read(value.id, codec))
    }
}
