package com.bennoura.laya.cognition

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.Collections

/** Stable key for one canonical object payload. */
public data class CanonicalRecordKey(
    public val objectType: String,
    public val recordId: CognitiveId
) {
    init {
        require(objectType.isNotBlank()) { "Canonical object type must not be blank" }
    }
}

/** Raised whenever canonical bytes cannot be decoded or their identity/integrity differs. */
public class CanonicalStoreIntegrityException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

/** A codec registry allows backup restoration to validate every stored type before state replacement. */
public class CanonicalCodecRegistry {
    private val decoders: MutableMap<String, (String) -> Any> = linkedMapOf()
    private val identityReaders: MutableMap<String, (Any) -> CognitiveId> = linkedMapOf()

    public fun <T : Any> register(
        codec: CanonicalCognitiveCodec<T>,
        idOf: (T) -> CognitiveId
    ): CanonicalCodecRegistry {
        require(codec.objectType !in decoders) { "A codec is already registered for ${codec.objectType}" }
        decoders[codec.objectType] = { json -> codec.decode(json) }
        identityReaders[codec.objectType] = { value ->
            @Suppress("UNCHECKED_CAST")
            idOf(value as T)
        }
        return this
    }

    internal fun verify(key: CanonicalRecordKey, json: String): Unit {
        val decoder = decoders[key.objectType]
            ?: throw CanonicalStoreIntegrityException("No canonical codec registered for ${key.objectType}")
        val identityReader = identityReaders.getValue(key.objectType)
        val decoded = try {
            decoder(json)
        } catch (failure: Throwable) {
            throw CanonicalStoreIntegrityException(
                "Canonical record ${key.objectType}/${key.recordId} failed integrity decoding",
                failure
            )
        }
        val decodedId = identityReader(decoded)
        if (decodedId != key.recordId) {
            throw CanonicalStoreIntegrityException(
                "Canonical record identity mismatch for ${key.objectType}/${key.recordId}"
            )
        }
    }

    internal fun decode(key: CanonicalRecordKey, json: String): Any {
        verify(key, json)
        return decoders.getValue(key.objectType)(json)
    }
}

/** Reasons are classifications, not free text, so audit metadata cannot accidentally copy erased content. */
public enum class CanonicalErasureReason {
    USER_REQUEST,
    RETENTION_POLICY,
    LEGAL_REQUIREMENT,
    DUPLICATE,
    OTHER
}

/** A projection invalidation marker; payload content is never copied here. */
public data class ProjectionInvalidation(
    public val subjectId: CognitiveId,
    public val markedAt: Instant
)

/** Content-free audit entry. The generated event ID is not a link to the erased subject. */
public data class AnonymousErasureAuditEntry(
    public val auditId: CognitiveId,
    public val erasedAt: Instant,
    public val reason: CanonicalErasureReason
)

/** Summary returned by an erasure transaction. */
public data class CanonicalErasureResult(
    public val erasedRecordCount: Int,
    public val invalidatedProjectionCount: Int,
    public val auditId: CognitiveId
)

/** A complete immutable backup snapshot, including projection markers and content-free audit entries. */
public class CanonicalBackup internal constructor(
    public val createdAt: Instant,
    records: Map<CanonicalRecordKey, String>,
    recordFingerprints: Map<CanonicalRecordKey, String>,
    invalidations: Set<ProjectionInvalidation>,
    auditEntries: List<AnonymousErasureAuditEntry>,
    public val manifestSha256: String
) {
    public val records: Map<CanonicalRecordKey, String> =
        Collections.unmodifiableMap(LinkedHashMap(records))
    public val recordFingerprints: Map<CanonicalRecordKey, String> =
        Collections.unmodifiableMap(LinkedHashMap(recordFingerprints))
    public val invalidations: Set<ProjectionInvalidation> =
        Collections.unmodifiableSet(LinkedHashSet(invalidations))
    public val auditEntries: List<AnonymousErasureAuditEntry> =
        Collections.unmodifiableList(auditEntries.toList())

    internal fun missingFingerprintCopy(key: CanonicalRecordKey): CanonicalBackup = CanonicalBackup(
        createdAt, records, recordFingerprints - key, invalidations, auditEntries, manifestSha256
    )

    internal fun corruptedCopy(key: CanonicalRecordKey, replacement: String): CanonicalBackup {
        val changed = LinkedHashMap(records)
        changed[key] = replacement
        return CanonicalBackup(
            createdAt, changed, recordFingerprints, invalidations, auditEntries, manifestSha256
        )
    }
}

/** Operations that the platform trust boundary must authorize before storage access. */
public enum class CanonicalStoreAction { READ, WRITE, ERASE, EXPORT_BACKUP, RESTORE_BACKUP, PURGE_PROJECTION }

/** Mandatory authorization delegate supplied by the platform boundary. */
public fun interface CanonicalStoreAccessController {
    public fun requireAuthorized(action: CanonicalStoreAction): Unit
}

/** Operations available inside one all-or-nothing transaction. */
public interface CognitiveCanonicalTransaction {
    public fun <T : Any> put(
        id: CognitiveId,
        codec: CanonicalCognitiveCodec<T>,
        value: T
    ): Unit

    public fun <T : Any> read(
        id: CognitiveId,
        codec: CanonicalCognitiveCodec<T>
    ): T?

    public fun <T : Any> readAll(codec: CanonicalCognitiveCodec<T>): List<T>

    /** Atomically replaces an existing current value and appends its immutable revision. */
    public fun <T : Any> replaceWithRevision(
        id: CognitiveId,
        codec: CanonicalCognitiveCodec<T>,
        value: T,
        revision: CognitiveRevision
    ): Unit

    public fun appendRevision(revision: CognitiveRevision): Unit

    public fun erase(
        subjectId: CognitiveId,
        ownedRecordIds: Set<CognitiveId>,
        erasedAt: Instant,
        reason: CanonicalErasureReason
    ): CanonicalErasureResult

    public fun pendingProjectionInvalidations(): Set<ProjectionInvalidation>

    public fun auditEntries(): List<AnonymousErasureAuditEntry>

    public fun acknowledgeProjectionInvalidation(subjectId: CognitiveId): Unit
}

/**
 * Platform-neutral canonical store contract. Implementations must commit a transaction
 * completely or leave the previous state unchanged.
 */
public interface CognitiveCanonicalStore {
    public fun <T> transaction(block: CognitiveCanonicalTransaction.() -> T): T

    public fun <T : Any> read(
        id: CognitiveId,
        codec: CanonicalCognitiveCodec<T>
    ): T?

    public fun exportBackup(createdAt: Instant): CanonicalBackup

    /** Validates the complete backup before atomically replacing the current snapshot. */
    public fun restoreBackup(backup: CanonicalBackup): Unit
}

/**
 * Reference implementation for deterministic tests and platform adapters.
 *
 * Each transaction operates on a private snapshot. The live snapshot is replaced only
 * after the caller block and all validation complete successfully. No Android, Room,
 * SQLite, coroutine, scheduler or background-worker dependency is used.
 */
public class InMemoryTransactionalCognitiveCanonicalStore(
    private val codecs: CanonicalCodecRegistry,
    private val accessController: CanonicalStoreAccessController
) : CognitiveCanonicalStore {
    private data class State(
        val records: LinkedHashMap<CanonicalRecordKey, String> = linkedMapOf(),
        val invalidations: LinkedHashSet<ProjectionInvalidation> = linkedSetOf(),
        val auditEntries: MutableList<AnonymousErasureAuditEntry> = mutableListOf()
    ) {
        fun copySnapshot(): State = State(
            LinkedHashMap(records),
            LinkedHashSet(invalidations),
            auditEntries.toMutableList()
        )
    }

    private val lock: Any = Any()
    private val transactionActive: ThreadLocal<Boolean> = ThreadLocal.withInitial { false }
    private var state: State = State()

    override fun <T> transaction(block: CognitiveCanonicalTransaction.() -> T): T {
        check(!transactionActive.get()) { "Nested canonical transactions are not supported" }
        synchronized(lock) {
            transactionActive.set(true)
            try {
                val working = state.copySnapshot()
                val transaction = Transaction(working)
                val result = transaction.block()
                state = working
                return result
            } finally {
                transactionActive.remove()
            }
        }
    }

    override fun <T : Any> read(id: CognitiveId, codec: CanonicalCognitiveCodec<T>): T? =
        synchronized(lock) {
            accessController.requireAuthorized(CanonicalStoreAction.READ)
            val key = CanonicalRecordKey(codec.objectType, id)
            val json = state.records[key] ?: return@synchronized null
            try {
                codecs.verify(key, json)
                codec.decode(json)
            } catch (failure: Throwable) {
                throw CanonicalStoreIntegrityException(
                    "Canonical read failed for ${codec.objectType}/$id",
                    failure
                )
            }
        }

    override fun exportBackup(createdAt: Instant): CanonicalBackup = synchronized(lock) {
        accessController.requireAuthorized(CanonicalStoreAction.EXPORT_BACKUP)
        val fingerprints = state.records.mapValues { (_, json) -> sha256(json) }
        val manifest = manifestFingerprint(createdAt, state.records, fingerprints, state.invalidations, state.auditEntries)
        CanonicalBackup(
            createdAt,
            state.records,
            fingerprints,
            state.invalidations,
            state.auditEntries,
            manifest
        )
    }

    override fun restoreBackup(backup: CanonicalBackup): Unit = synchronized(lock) {
        accessController.requireAuthorized(CanonicalStoreAction.RESTORE_BACKUP)
        validateBackup(backup)
        val replacement = State(
            LinkedHashMap(backup.records),
            LinkedHashSet(backup.invalidations),
            backup.auditEntries.toMutableList()
        )
        state = replacement
    }

    /** Test-only corruption hook; production callers should never mutate canonical bytes. */
    internal fun corruptRecordForTesting(key: CanonicalRecordKey, replacement: String): Unit =
        synchronized(lock) {
            check(key in state.records) { "Record does not exist" }
            state.records[key] = replacement
        }

    private fun validateBackup(backup: CanonicalBackup): Unit {
        if (backup.records.keys != backup.recordFingerprints.keys) {
            throw CanonicalStoreIntegrityException("Backup manifest does not cover exactly every canonical record")
        }
        backup.records.forEach { (key, json) ->
            val actualFingerprint = sha256(json)
            if (backup.recordFingerprints[key] != actualFingerprint) {
                throw CanonicalStoreIntegrityException("Backup record fingerprint mismatch for $key")
            }
            codecs.verify(key, json)
        }
        val expectedManifest = manifestFingerprint(
            backup.createdAt,
            backup.records,
            backup.recordFingerprints,
            backup.invalidations,
            backup.auditEntries
        )
        if (!constantTimeEquals(expectedManifest, backup.manifestSha256)) {
            throw CanonicalStoreIntegrityException("Backup manifest SHA-256 integrity check failed")
        }
    }

    private inner class Transaction(
        private val working: State
    ) : CognitiveCanonicalTransaction {
        override fun <T : Any> put(
            id: CognitiveId,
            codec: CanonicalCognitiveCodec<T>,
            value: T
        ): Unit {
            accessController.requireAuthorized(CanonicalStoreAction.WRITE)
            require(codec.objectType != REVISION_OBJECT_TYPE) {
                "CognitiveRevision records must be appended with appendRevision"
            }
            val initialRevision = (value as? CognitiveRevisioned)?.revision
            require(initialRevision == null || initialRevision == 1) {
                "A newly inserted revisioned record must begin at revision 1"
            }
            val key = CanonicalRecordKey(codec.objectType, id)
            require(key !in working.records) { "Canonical record already exists: $key" }
            val encoded = codec.encode(value)
            codecs.verify(key, encoded.json)
            working.records[key] = encoded.json
        }

        override fun <T : Any> read(
            id: CognitiveId,
            codec: CanonicalCognitiveCodec<T>
        ): T? {
            accessController.requireAuthorized(CanonicalStoreAction.READ)
            val key = CanonicalRecordKey(codec.objectType, id)
            val json = working.records[key] ?: return null
            return try {
                codecs.verify(key, json)
                codec.decode(json)
            } catch (failure: Throwable) {
                throw CanonicalStoreIntegrityException("Canonical transaction read failed for $key", failure)
            }
        }

        override fun <T : Any> readAll(codec: CanonicalCognitiveCodec<T>): List<T> {
            accessController.requireAuthorized(CanonicalStoreAction.READ)
            return working.records.entries
                .filter { it.key.objectType == codec.objectType }
                .sortedBy { it.key.recordId.value }
                .map { (key, json) ->
                    try {
                        codecs.verify(key, json)
                        codec.decode(json)
                    } catch (failure: Throwable) {
                        throw CanonicalStoreIntegrityException("Canonical transaction read failed for $key", failure)
                    }
                }
        }

        override fun <T : Any> replaceWithRevision(
            id: CognitiveId,
            codec: CanonicalCognitiveCodec<T>,
            value: T,
            revision: CognitiveRevision
        ): Unit {
            accessController.requireAuthorized(CanonicalStoreAction.WRITE)
            val key = CanonicalRecordKey(codec.objectType, id)
            require(key in working.records) { "Canonical record does not exist: $key" }
            require(revision.subjectId == id) { "Revision subject must match the replaced record" }
            require(revision.revisionNumber > 1) {
                "Replacing an existing record requires a revision number greater than one"
            }
            require(revision.changeKind != RevisionChangeKind.CREATED) {
                "An existing record cannot be assigned a CREATED revision"
            }
            val objectRevision = (value as? CognitiveRevisioned)?.revision
            require(objectRevision == null || objectRevision == revision.revisionNumber) {
                "The replaced object's revision must match the appended revision number"
            }
            val currentJson = working.records.getValue(key)
            val currentValue = codecs.decode(key, currentJson)
            val currentRevision = (currentValue as? CognitiveRevisioned)?.revision
            if (currentRevision != null) {
                val latestStoredRevision = loadRevisionHistory(setOf(id)).maxByOrNull { it.revisionNumber }
                require(latestStoredRevision?.revisionNumber == currentRevision) {
                    "The current object's revision must match its latest stored revision before replacement"
                }
            }
            val encoded = codec.encode(value)
            codecs.verify(key, encoded.json)
            appendRevisionRecord(revision)
            working.records[key] = encoded.json
        }

        override fun appendRevision(revision: CognitiveRevision): Unit {
            accessController.requireAuthorized(CanonicalStoreAction.WRITE)
            val revisionCodec = CanonicalCognitiveCodecs.forRevision()
            val subjectEntry = working.records.entries.firstOrNull {
                it.key.recordId == revision.subjectId && it.key.objectType != revisionCodec.objectType
            }
            if (subjectEntry != null) {
                val currentSubject = codecs.decode(subjectEntry.key, subjectEntry.value)
                val currentRevision = (currentSubject as? CognitiveRevisioned)?.revision
                require(currentRevision == null ||
                    (currentRevision == 1 && revision.revisionNumber == 1)) {
                    "Subsequent revisions of revisioned records must use replaceWithRevision"
                }
            }
            appendRevisionRecord(revision)
        }

        private fun appendRevisionRecord(revision: CognitiveRevision): Unit {
            val codec = CanonicalCognitiveCodecs.forRevision()
            val key = CanonicalRecordKey(codec.objectType, revision.id)
            require(key !in working.records) { "Revision IDs are append-only and cannot be reused" }
            require(working.records.keys.any { it.recordId == revision.subjectId }) {
                "A revision cannot be appended without its canonical subject record"
            }
            val history = loadRevisionHistory(setOf(revision.subjectId))
                .sortedBy { it.revisionNumber }
            if (revision.revisionNumber == 1) {
                require(history.isEmpty()) { "The first revision already exists for this subject" }
                require(revision.predecessorRevisionId == null) {
                    "The first revision cannot have a predecessor"
                }
            } else {
                val previous = history.lastOrNull()
                    ?: throw IllegalArgumentException("A predecessor revision must already exist")
                require(revision.predecessorRevisionId == previous.id) {
                    "Revision predecessor must be the latest stored revision"
                }
                require(revision.revisionNumber == previous.revisionNumber + 1) {
                    "Revision number must increment exactly by one"
                }
            }
            val encoded = codec.encode(revision)
            codecs.verify(key, encoded.json)
            working.records[key] = encoded.json
        }

        override fun erase(
            subjectId: CognitiveId,
            ownedRecordIds: Set<CognitiveId>,
            erasedAt: Instant,
            reason: CanonicalErasureReason
        ): CanonicalErasureResult {
            accessController.requireAuthorized(CanonicalStoreAction.ERASE)
            val idsToErase = ownedRecordIds + subjectId
            val revisionCodec = CanonicalCognitiveCodecs.forRevision()
            val revisionHistory = loadRevisionHistory(idsToErase)
                .map { it.id }
                .toSet()
            val keysToErase = working.records.keys.filter { key ->
                key.recordId in idsToErase ||
                    key.objectType == revisionCodec.objectType && key.recordId in revisionHistory
            }
            keysToErase.forEach(working.records::remove)
            val invalidationIds = idsToErase + subjectId
            invalidationIds.forEach { working.invalidations.add(ProjectionInvalidation(it, erasedAt)) }
            val auditId = CognitiveId.generate()
            working.auditEntries.add(AnonymousErasureAuditEntry(auditId, erasedAt, reason))
            return CanonicalErasureResult(
                erasedRecordCount = keysToErase.size,
                invalidatedProjectionCount = invalidationIds.size,
                auditId = auditId
            )
        }

        private fun loadRevisionHistory(subjectIds: Set<CognitiveId>): List<CognitiveRevision> {
            val codec = CanonicalCognitiveCodecs.forRevision()
            return working.records.entries
                .filter { it.key.objectType == codec.objectType }
                .map { (key, json) ->
                    try {
                        codecs.verify(key, json)
                        codec.decode(json)
                    } catch (failure: Throwable) {
                        throw CanonicalStoreIntegrityException(
                            "Canonical revision record failed integrity decoding for $key",
                            failure
                        )
                    }
                }
                .filter { it.subjectId in subjectIds }
        }

        override fun pendingProjectionInvalidations(): Set<ProjectionInvalidation> {
            accessController.requireAuthorized(CanonicalStoreAction.READ)
            return working.invalidations.toSet()
        }

        override fun auditEntries(): List<AnonymousErasureAuditEntry> {
            accessController.requireAuthorized(CanonicalStoreAction.READ)
            return working.auditEntries.toList()
        }

        override fun acknowledgeProjectionInvalidation(subjectId: CognitiveId): Unit {
            accessController.requireAuthorized(CanonicalStoreAction.PURGE_PROJECTION)
            working.invalidations.removeIf { it.subjectId == subjectId }
        }
    }

    private companion object {
        const val REVISION_OBJECT_TYPE: String = "cognitive-revision"

        fun sha256(value: String): String =
            
                MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)).toLowercaseHex()

        fun manifestFingerprint(
            createdAt: Instant,
            records: Map<CanonicalRecordKey, String>,
            fingerprints: Map<CanonicalRecordKey, String>,
            invalidations: Set<ProjectionInvalidation>,
            auditEntries: List<AnonymousErasureAuditEntry>
        ): String {
            val material = buildString {
                append("createdAt=").append(createdAt).append('\n')
                records.keys.sortedWith(compareBy<CanonicalRecordKey>({ it.objectType }, { it.recordId.value }))
                    .forEach { key ->
                        append("record=").append(key.objectType).append('|')
                            .append(key.recordId.value).append('|')
                            .append(fingerprints[key]).append('\n')
                    }
                invalidations.sortedWith(
                    compareBy<ProjectionInvalidation>({ it.subjectId.value }, { it.markedAt })
                ).forEach {
                    append("projection=").append(it.subjectId.value).append('|')
                        .append(it.markedAt).append('\n')
                }
                auditEntries.sortedBy { it.auditId.value }.forEach {
                    append("audit=").append(it.auditId.value).append('|')
                        .append(it.erasedAt).append('|').append(it.reason.name).append('\n')
                }
            }
            return sha256(material)
        }

        fun constantTimeEquals(first: String, second: String): Boolean =
            MessageDigest.isEqual(
                first.toByteArray(StandardCharsets.US_ASCII),
                second.toByteArray(StandardCharsets.US_ASCII)
            )
    }
}
