package com.bennoura.laya.cognition

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Durable JVM file adapter. The supplied directory must be dedicated to the canonical
 * cognitive store and must not be the legacy vault/Room database directory.
 *
 * Every commit serializes a complete validated snapshot to a sibling temporary file,
 * forces it to stable storage, then atomically replaces the store file. No legacy files
 * are opened or modified by this adapter.
 */
private object CanonicalStoreFileLocks {
    private val locks = ConcurrentHashMap<Path, ReentrantLock>()
    fun lockFor(path: Path): ReentrantLock = locks.computeIfAbsent(path) { ReentrantLock() }
}

public class FileBackedCognitiveCanonicalStore(
    private val storeFile: Path,
    private val codecs: CanonicalCodecRegistry,
    private val accessController: CanonicalStoreAccessController,
    private val config: CanonicalStoreFileConfig = CanonicalStoreFileConfig()
) : CognitiveCanonicalStore {
    private val normalizedStoreFile = storeFile.toAbsolutePath().normalize()
    private val lock = CanonicalStoreFileLocks.lockFor(normalizedStoreFile)
    private var delegate: InMemoryTransactionalCognitiveCanonicalStore = newEmptyStore()
    private var storeInitialized: Boolean = false

    init {
        require(normalizedStoreFile.fileName != null)
        Files.createDirectories(requireNotNull(normalizedStoreFile.parent))
        lock.withLock {
            withFileLock {
                if (Files.exists(normalizedStoreFile)) {
                    delegate.restoreBackup(readSnapshot(normalizedStoreFile))
                    storeInitialized = true
                }
            }
        }
    }

    override fun <T> transaction(block: CognitiveCanonicalTransaction.() -> T): T = lock.withLock {
        withFileLock {
            refreshFromDisk()
            val candidate = newEmptyStore()
            candidate.restoreBackup(delegate.exportBackup(java.time.Instant.EPOCH))
            val result = candidate.transaction {
                val guarded = GuardedTransaction(this, accessController)
                guarded.block()
            }
            val snapshot = candidate.exportBackup(java.time.Instant.EPOCH)
            persist(snapshot)
            delegate = candidate
            storeInitialized = true
            result
        }
    }

    override fun <T : Any> read(id: CognitiveId, codec: CanonicalCognitiveCodec<T>): T? = lock.withLock {
        accessController.requireAuthorized(CanonicalStoreAction.READ)
        withFileLock {
            refreshFromDisk()
            delegate.read(id, codec)
        }
    }

    override fun exportBackup(createdAt: java.time.Instant): CanonicalBackup = lock.withLock {
        accessController.requireAuthorized(CanonicalStoreAction.EXPORT_BACKUP)
        withFileLock {
            refreshFromDisk()
            delegate.exportBackup(createdAt)
        }
    }

    override fun restoreBackup(backup: CanonicalBackup): Unit = lock.withLock {
        accessController.requireAuthorized(CanonicalStoreAction.RESTORE_BACKUP)
        withFileLock {
            val candidate = newEmptyStore()
            candidate.restoreBackup(backup)
            persist(backup)
            delegate = candidate
            storeInitialized = true
        }
    }

    /** Writes a separately restorable, integrity-manifested backup file. */
    public fun exportBackupTo(backupFile: Path, createdAt: java.time.Instant): Unit = lock.withLock {
        accessController.requireAuthorized(CanonicalStoreAction.EXPORT_BACKUP)
        withFileLock {
            refreshFromDisk()
            require(backupFile.toAbsolutePath().normalize() != normalizedStoreFile) {
                "Backup destination must not replace the live canonical store"
            }
            persist(delegate.exportBackup(createdAt), backupFile)
        }
    }

    /** Validates a complete backup file before atomically replacing the live store. */
    public fun restoreBackupFrom(backupFile: Path): Unit = lock.withLock {
        accessController.requireAuthorized(CanonicalStoreAction.RESTORE_BACKUP)
        withFileLock {
            require(backupFile.toAbsolutePath().normalize() != normalizedStoreFile) {
                "Backup source must be separate from the live canonical store"
            }
            val backup = readSnapshot(backupFile)
            val candidate = newEmptyStore()
            candidate.restoreBackup(backup)
            persist(backup)
            delegate = candidate
            storeInitialized = true
        }
    }

    private fun refreshFromDisk(): Unit {
        if (Files.exists(normalizedStoreFile)) {
            val candidate = newEmptyStore()
            candidate.restoreBackup(readSnapshot(normalizedStoreFile))
            delegate = candidate
            storeInitialized = true
        } else if (storeInitialized) {
            throw CanonicalStoreIntegrityException("Canonical store file disappeared after initialization")
        } else {
            delegate = newEmptyStore()
        }
    }

    private fun <T> withFileLock(block: () -> T): T {
        val parent = requireNotNull(normalizedStoreFile.parent)
        Files.createDirectories(parent)
        val lockPath = normalizedStoreFile.resolveSibling(normalizedStoreFile.fileName.toString() + ".lock")
        return FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use { block() }
        }
    }

    private fun newEmptyStore(): InMemoryTransactionalCognitiveCanonicalStore =
        InMemoryTransactionalCognitiveCanonicalStore(codecs, CanonicalStoreAccessController { })

    private fun persist(
        backup: CanonicalBackup,
        destination: Path = normalizedStoreFile
    ): Unit {
        val absolute = destination.toAbsolutePath().normalize()
        val parent = absolute.parent
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, absolute.fileName.toString().padEnd(3, '_'), ".pending")
        try {
            DataOutputStream(BufferedOutputStream(Files.newOutputStream(
                temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING
            ))).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                writeString(out, backup.createdAt.toString())
                val keys = backup.records.keys.sortedWith(compareBy<CanonicalRecordKey>({ it.objectType }, { it.recordId.value }))
                out.writeInt(keys.size)
                keys.forEach { key ->
                    writeString(out, key.objectType)
                    writeString(out, key.recordId.value)
                    writeString(out, backup.records.getValue(key))
                    writeString(out, backup.recordFingerprints.getValue(key))
                }
                val invalidations = backup.invalidations.sortedWith(compareBy<ProjectionInvalidation>({ it.subjectId.value }, { it.markedAt }))
                out.writeInt(invalidations.size)
                invalidations.forEach { writeString(out, it.subjectId.value); writeString(out, it.markedAt.toString()) }
                out.writeInt(backup.auditEntries.size)
                backup.auditEntries.sortedBy { it.auditId.value }.forEach {
                    writeString(out, it.auditId.value); writeString(out, it.erasedAt.toString()); writeString(out, it.reason.name)
                }
                writeString(out, backup.manifestSha256)
                out.flush()
            }
            require(Files.size(temp) <= config.maximumFileBytes) {
                "Canonical snapshot exceeds the configured maximum file size"
            }
            FileChannel.open(temp, StandardOpenOption.WRITE).use { it.force(true) }
            try {
                Files.move(temp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (unsupported: java.nio.file.AtomicMoveNotSupportedException) {
                throw IllegalStateException("Atomic replacement is required for canonical persistence", unsupported)
            }
            FileChannel.open(parent, StandardOpenOption.READ).use { it.force(true) }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun readSnapshot(path: Path): CanonicalBackup {
        try {
            require(Files.size(path) <= config.maximumFileBytes) {
                "Canonical snapshot exceeds the configured maximum file size"
            }
            DataInputStream(BufferedInputStream(Files.newInputStream(path, StandardOpenOption.READ))).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) {
                    throw CanonicalStoreIntegrityException("Unsupported canonical store file format")
                }
                val createdAt = java.time.Instant.parse(readString(input))
                val count = input.readInt()
                if (count < 0 || count > config.maximumEntries) throw CanonicalStoreIntegrityException("Invalid canonical record count")
                val records = linkedMapOf<CanonicalRecordKey, String>()
                val fingerprints = linkedMapOf<CanonicalRecordKey, String>()
                repeat(count) {
                    val key = CanonicalRecordKey(readString(input), CognitiveId.parse(readString(input)))
                    if (records.put(key, readString(input)) != null) throw CanonicalStoreIntegrityException("Duplicate canonical record key")
                    fingerprints[key] = readString(input)
                }
                val invalidationCount = input.readInt()
                if (invalidationCount < 0 || invalidationCount > config.maximumEntries) throw CanonicalStoreIntegrityException("Invalid invalidation count")
                val invalidations = linkedSetOf<ProjectionInvalidation>()
                repeat(invalidationCount) { invalidations += ProjectionInvalidation(CognitiveId.parse(readString(input)), java.time.Instant.parse(readString(input))) }
                val auditCount = input.readInt()
                if (auditCount < 0 || auditCount > config.maximumEntries) throw CanonicalStoreIntegrityException("Invalid audit count")
                val audits = mutableListOf<AnonymousErasureAuditEntry>()
                repeat(auditCount) {
                    audits += AnonymousErasureAuditEntry(
                        CognitiveId.parse(readString(input)), java.time.Instant.parse(readString(input)),
                        CanonicalErasureReason.valueOf(readString(input))
                    )
                }
                val manifest = readString(input)
                if (input.read() != -1) throw CanonicalStoreIntegrityException("Trailing bytes in canonical store")
                if (records.keys != fingerprints.keys) throw CanonicalStoreIntegrityException("Fingerprint index mismatch")
                records.forEach { (key, value) ->
                    val actual = sha256(value)
                    if (!MessageDigest.isEqual(actual.toByteArray(), fingerprints.getValue(key).toByteArray())) {
                        throw CanonicalStoreIntegrityException("On-disk record fingerprint mismatch")
                    }
                }
                return CanonicalBackup(createdAt, records, fingerprints, invalidations, audits, manifest)
            }
        } catch (failure: CanonicalStoreIntegrityException) {
            throw failure
        } catch (failure: Exception) {
            throw CanonicalStoreIntegrityException("Cannot read canonical store file", failure)
        }
    }

    private class GuardedTransaction(
        private val delegate: CognitiveCanonicalTransaction,
        private val access: CanonicalStoreAccessController
    ) : CognitiveCanonicalTransaction {
        override fun <T : Any> put(id: CognitiveId, codec: CanonicalCognitiveCodec<T>, value: T) {
            access.requireAuthorized(CanonicalStoreAction.WRITE); delegate.put(id, codec, value)
        }
        override fun <T : Any> read(id: CognitiveId, codec: CanonicalCognitiveCodec<T>): T? {
            access.requireAuthorized(CanonicalStoreAction.READ); return delegate.read(id, codec)
        }
        override fun <T : Any> readAll(codec: CanonicalCognitiveCodec<T>): List<T> {
            access.requireAuthorized(CanonicalStoreAction.READ); return delegate.readAll(codec)
        }
        override fun <T : Any> replaceWithRevision(id: CognitiveId, codec: CanonicalCognitiveCodec<T>, value: T, revision: CognitiveRevision) {
            access.requireAuthorized(CanonicalStoreAction.WRITE); delegate.replaceWithRevision(id, codec, value, revision)
        }
        override fun appendRevision(revision: CognitiveRevision) {
            access.requireAuthorized(CanonicalStoreAction.WRITE); delegate.appendRevision(revision)
        }
        override fun erase(subjectId: CognitiveId, ownedRecordIds: Set<CognitiveId>, erasedAt: java.time.Instant, reason: CanonicalErasureReason): CanonicalErasureResult {
            access.requireAuthorized(CanonicalStoreAction.ERASE); return delegate.erase(subjectId, ownedRecordIds, erasedAt, reason)
        }
        override fun pendingProjectionInvalidations(): Set<ProjectionInvalidation> {
            access.requireAuthorized(CanonicalStoreAction.READ); return delegate.pendingProjectionInvalidations()
        }
        override fun auditEntries(): List<AnonymousErasureAuditEntry> {
            access.requireAuthorized(CanonicalStoreAction.READ); return delegate.auditEntries()
        }
        override fun acknowledgeProjectionInvalidation(subjectId: CognitiveId) {
            access.requireAuthorized(CanonicalStoreAction.PURGE_PROJECTION); delegate.acknowledgeProjectionInvalidation(subjectId)
        }
    }

    private fun writeString(output: DataOutputStream, value: String): Unit {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= config.maximumStringBytes) {
            "Canonical store field exceeds the configured maximum size"
        }
        output.writeInt(bytes.size)
        output.write(bytes)
    }

    private fun readString(input: DataInputStream): String {
        val size = input.readInt()
        if (size < 0 || size > config.maximumStringBytes) {
            throw CanonicalStoreIntegrityException("Invalid canonical store string length")
        }
        val bytes = ByteArray(size)
        input.readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private companion object {
        const val MAGIC: Int = 0x4C415943
        const val VERSION: Int = 1
        fun sha256(value: String): String = 
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)).toLowercaseHex()
    }
}
