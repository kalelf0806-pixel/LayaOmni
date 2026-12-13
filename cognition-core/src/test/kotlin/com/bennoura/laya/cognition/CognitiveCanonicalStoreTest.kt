package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

public class CognitiveCanonicalStoreTest {
    private val now: Instant = Instant.parse("2026-12-11T00:00:00.123456789Z")
    private val claimCodec = CanonicalCognitiveCodecs.forClaim()
    private val revisionCodec = CanonicalCognitiveCodecs.forRevision()
    private val evidenceCodec = CanonicalCognitiveCodecs.forEvidence()
    private val sourceCodec = CanonicalCognitiveCodecs.forSource()

    private fun newStore(): InMemoryTransactionalCognitiveCanonicalStore =
        InMemoryTransactionalCognitiveCanonicalStore(
            CanonicalCodecRegistry()
                .register(claimCodec) { it.id }
                .register(revisionCodec) { it.id }
                .register(evidenceCodec) { it.id }
                .register(sourceCodec) { it.id }
                .register(CanonicalCognitiveCodecs.forConcept()) { it.id }
                .register(CanonicalCognitiveCodecs.forCompetency()) { it.id }
                .register(CanonicalCognitiveCodecs.forObjective()) { it.id }
                .register(CanonicalCognitiveCodecs.forIntention()) { it.id },
            CanonicalStoreAccessController { }
        )

    private fun claim(statement: String = "A synthetic proposition"): CognitiveClaim =
        CognitiveClaim(
            statement = statement,
            domain = "test",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = now
        )

    private fun revision(
        subjectId: CognitiveId,
        number: Int,
        predecessor: CognitiveId? = null
    ): CognitiveRevision = CognitiveRevision(
        subjectId = subjectId,
        revisionNumber = number,
        predecessorRevisionId = predecessor,
        changeKind = if (number == 1) RevisionChangeKind.CREATED else RevisionChangeKind.UPDATED,
        reason = if (number == 1) "Initial synthetic record" else "Synthetic update",
        createdAt = now.plusSeconds(number.toLong())
    )

    @Test
    public fun transactionRollsBackEveryWriteWhenFailureOccursMidTransaction(): Unit {
        val store = newStore()
        val claim = claim()
        val source = CognitiveSource(
            kind = CognitiveSourceKind.DOCUMENT,
            locator = "synthetic://source/1"
        )
        val failure = assertFailsWith<IllegalStateException> {
            store.transaction {
                put(claim.id, claimCodec, claim)
                put(source.id, sourceCodec, source)
                error("Injected failure after two writes")
            }
        }
        assertEquals("Injected failure after two writes", failure.message)
        assertNull(store.read(claim.id, claimCodec))
        assertTrue(store.exportBackup(now).records.isEmpty())
    }

    @Test
    public fun revisionAppendAndEraseDoNotRequireSeparateReadAuthorization(): Unit {
        val store = InMemoryTransactionalCognitiveCanonicalStore(
            CanonicalCodecRegistry()
                .register(claimCodec) { it.id }
                .register(revisionCodec) { it.id },
            CanonicalStoreAccessController { action ->
                if (action == CanonicalStoreAction.READ) {
                    throw SecurityException("Read access is intentionally denied")
                }
            }
        )
        val value = claim("Write-only then erase")
        store.transaction {
            put(value.id, claimCodec, value)
            appendRevision(revision(value.id, 1))
        }
        store.transaction {
            erase(value.id, emptySet(), now, CanonicalErasureReason.USER_REQUEST)
        }
        assertTrue(store.exportBackup(now).records.isEmpty())
    }

    @Test
    public fun deniedWriteAuthorizationRollsBackTheWholeTransaction(): Unit {
        val store = InMemoryTransactionalCognitiveCanonicalStore(
            CanonicalCodecRegistry().register(claimCodec) { it.id },
            CanonicalStoreAccessController { action ->
                if (action == CanonicalStoreAction.WRITE) throw SecurityException("Write not authorized")
            }
        )
        val value = claim()
        assertFailsWith<SecurityException> { store.transaction { put(value.id, claimCodec, value) } }
        assertTrue(store.exportBackup(now).records.isEmpty())
    }

    @Test
    public fun canonicalReadsDetectInMemoryPayloadCorruption(): Unit {
        val store = newStore()
        val value = claim()
        store.transaction { put(value.id, claimCodec, value) }
        store.corruptRecordForTesting(
            CanonicalRecordKey(claimCodec.objectType, value.id),
            """{"formatVersion":1,"objectType":"cognitive-claim","schemaVersion":1,"payload":{},"sha256":"${"0".repeat(64)}"}"""
        )
        assertFailsWith<CanonicalStoreIntegrityException> {
            store.read(value.id, claimCodec)
        }
    }

    @Test
    public fun revisionsMustBeAppendOnlyAndExactlySequential(): Unit {
        val store = newStore()
        val value = CognitiveSource(kind = CognitiveSourceKind.DOCUMENT, locator = "synthetic://revision-ledger")
        val first = revision(value.id, 1)
        store.transaction {
            put(value.id, sourceCodec, value)
            appendRevision(first)
        }

        assertFailsWith<IllegalArgumentException> {
            store.transaction { appendRevision(revision(value.id, 3, first.id)) }
        }
        assertFailsWith<IllegalArgumentException> {
            store.transaction { appendRevision(revision(value.id, 2, CognitiveId.generate())) }
        }

        val second = revision(value.id, 2, first.id)
        store.transaction { appendRevision(second) }
        assertEquals(listOf(first, second), store.readAllForTest(revisionCodec).sortedBy { it.revisionNumber })
        assertFailsWith<IllegalArgumentException> {
            store.transaction { appendRevision(second) }
        }
    }

    @Test
    public fun versionedRecordsRequireAtomicReplacementForSubsequentRevisions(): Unit {
        val store = newStore()
        val original = claim("Versioned current record")
        val first = revision(original.id, 1)
        store.transaction {
            put(original.id, claimCodec, original)
            appendRevision(first)
        }

        val second = revision(original.id, 2, first.id)
        assertFailsWith<IllegalArgumentException> {
            store.transaction { appendRevision(second) }
        }
        assertEquals(original, store.read(original.id, claimCodec))
        assertEquals(listOf(first), store.readAllForTest(revisionCodec).sortedBy { it.revisionNumber })

        val updated = original.copy(statement = "Updated atomically", revision = 2)
        store.transaction {
            replaceWithRevision(original.id, claimCodec, updated, second)
        }
        assertEquals(updated, store.read(original.id, claimCodec))
        assertEquals(
            listOf(first, second),
            store.readAllForTest(revisionCodec).sortedBy { it.revisionNumber }
        )
    }

    @Test
    public fun putRejectsVersionedRecordsThatDoNotStartAtRevisionOne(): Unit {
        val store = newStore()
        val invalid = claim("Invalid initial revision").copy(revision = 2)
        assertFailsWith<IllegalArgumentException> {
            store.transaction { put(invalid.id, claimCodec, invalid) }
        }
        assertTrue(store.exportBackup(now).records.isEmpty())
    }

    @Test
    public fun revisionCannotBeAppendedWithoutItsCanonicalSubject(): Unit {
        val store = newStore()
        val orphan = revision(CognitiveId.generate(), 1)
        assertFailsWith<IllegalArgumentException> { store.transaction { appendRevision(orphan) } }
        assertTrue(store.exportBackup(now).records.isEmpty())
    }

    @Test
    public fun erasureRemovesCanonicalPayloadsAndLeavesContentFreeAudit(): Unit {
        val store = newStore()
        val value = claim("SENSITIVE SYNTHETIC CONTENT MUST NOT SURVIVE")
        val evidence = CognitiveEvidence(
            sourceId = CognitiveId.generate(),
            kind = EvidenceKind.EXCERPT,
            locator = "synthetic://evidence/1",
            content = "SENSITIVE EVIDENCE BODY"
        )
        val first = revision(value.id, 1)
        store.transaction {
            put(value.id, claimCodec, value)
            put(evidence.id, evidenceCodec, evidence)
            appendRevision(first)
            appendRevision(revision(evidence.id, 1))
        }

        val erased = store.transaction {
            erase(
                subjectId = value.id,
                ownedRecordIds = setOf(evidence.id),
                erasedAt = now.plusSeconds(5),
                reason = CanonicalErasureReason.USER_REQUEST
            )
        }

        assertEquals(4, erased.erasedRecordCount)
        assertNull(store.read(value.id, claimCodec))
        assertNull(store.read(evidence.id, evidenceCodec))
        val backup = store.exportBackup(now.plusSeconds(6))
        assertTrue(backup.records.isEmpty())
        assertTrue(backup.invalidations.any { it.subjectId == value.id })
        assertEquals(1, backup.auditEntries.size)
        val audit = backup.auditEntries.single()
        assertEquals(erased.auditId, audit.auditId)
        assertEquals(CanonicalErasureReason.USER_REQUEST, audit.reason)
        assertFalse(audit.toString().contains("SENSITIVE"))
        assertFalse(backup.auditEntries.toString().contains("SENSITIVE"))
    }

    @Test
    public fun validBackupRestoresAtomicallyAndCorruptBackupIsRejectedWithoutReplacingState(): Unit {
        val sourceStore = newStore()
        val original = claim("Backup source")
        val source = CognitiveSource(kind = CognitiveSourceKind.DOCUMENT, locator = "synthetic://backup")
        sourceStore.transaction {
            put(original.id, claimCodec, original)
            put(source.id, sourceCodec, source)
        }
        val backup = sourceStore.exportBackup(now)

        val targetStore = newStore()
        val existing = claim("Must remain after failed restore")
        targetStore.transaction { put(existing.id, claimCodec, existing) }

        val corrupt = backup.corruptedCopy(
            CanonicalRecordKey(claimCodec.objectType, original.id),
            backup.records.getValue(CanonicalRecordKey(claimCodec.objectType, original.id)).replace(
                "Backup source",
                "Tampered backup"
            )
        )
        assertFailsWith<CanonicalStoreIntegrityException> { targetStore.restoreBackup(corrupt) }
        assertEquals(existing, targetStore.read(existing.id, claimCodec))
        assertNull(targetStore.read(original.id, claimCodec))

        targetStore.restoreBackup(backup)
        assertEquals(original, targetStore.read(original.id, claimCodec))
        assertEquals(source, targetStore.read(source.id, sourceCodec))
        assertNull(targetStore.read(existing.id, claimCodec))
    }

    @Test
    public fun backupRejectsMissingManifestEntryAndUnknownCanonicalCodec(): Unit {
        val store = newStore()
        val value = claim()
        store.transaction { put(value.id, claimCodec, value) }
        val backup = store.exportBackup(now)
        val key = CanonicalRecordKey(claimCodec.objectType, value.id)
        assertNotNull(backup.recordFingerprints[key])
        assertFailsWith<CanonicalStoreIntegrityException> {
            store.restoreBackup(backup.missingFingerprintCopy(key))
        }
        val missingCodecStore = InMemoryTransactionalCognitiveCanonicalStore(
            CanonicalCodecRegistry(),
            CanonicalStoreAccessController { }
        )
        assertFailsWith<CanonicalStoreIntegrityException> { missingCodecStore.restoreBackup(backup) }
    }

    @Test
    public fun replacingCurrentValueAndAppendingRevisionAreOneAtomicOperation(): Unit {
        val store = newStore()
        val original = claim("Original statement")
        val first = revision(original.id, 1)
        store.transaction {
            put(original.id, claimCodec, original)
            appendRevision(first)
        }
        val updated = original.copy(statement = "Corrected statement", revision = 2)
        val second = revision(original.id, 2, first.id)
        store.transaction { replaceWithRevision(original.id, claimCodec, updated, second) }
        assertEquals(updated, store.read(original.id, claimCodec))
        assertEquals(listOf(first, second), store.readAllForTest(revisionCodec).sortedBy { it.revisionNumber })
        assertFailsWith<IllegalArgumentException> {
            store.transaction {
                replaceWithRevision(
                    original.id,
                    claimCodec,
                    updated.copy(statement = "Uncommitted invalid update", revision = 3),
                    revision(original.id, 4, second.id)
                )
            }
        }
        assertEquals(updated, store.read(original.id, claimCodec))
        assertEquals(listOf(first, second), store.readAllForTest(revisionCodec).sortedBy { it.revisionNumber })
    }

    @Test
    public fun replaceWithRevisionRejectsMismatchBetweenObjectAndRevisionNumbers(): Unit {
        val store = newStore()

        fun <T : CognitiveRevisioned> assertMismatch(
            codec: CanonicalCognitiveCodec<T>,
            id: CognitiveId,
            original: T,
            mismatched: T
        ): Unit {
            val first = revision(id, 1)
            store.transaction {
                put(id, codec, original)
                appendRevision(first)
            }
            assertFailsWith<IllegalArgumentException> {
                store.transaction {
                    replaceWithRevision(id, codec, mismatched, revision(id, 2, first.id))
                }
            }
            assertEquals(original, store.read(id, codec))
            assertEquals(
                listOf(first),
                store.readAllForTest(revisionCodec).filter { it.subjectId == id }.sortedBy { it.revisionNumber }
            )
        }

        val claim = claim("Versioned claim")
        assertMismatch(claimCodec, claim.id, claim, claim.copy(revision = 3))

        val conceptCodec = CanonicalCognitiveCodecs.forConcept()
        val concept = CognitiveConcept(labels = mapOf("en" to "Water"))
        assertMismatch(conceptCodec, concept.id, concept, concept.copy(revision = 3))

        val competencyCodec = CanonicalCognitiveCodecs.forCompetency()
        val competency = CognitiveCompetency(
            name = "Measure temperature",
            domain = "physics",
            description = "A synthetic measurement capability",
            method = "Use a calibrated thermometer",
            preconditions = listOf("Calibration is current"),
            requiredResources = listOf("Thermometer"),
            risks = listOf("Calibration drift"),
            validationTests = listOf(
                CompetencyValidationTest("basic", "Basic validation", "Expected result")
            ),
            createdAt = now
        )
        assertMismatch(competencyCodec, competency.id, competency, competency.copy(revision = 3))

        val objectiveCodec = CanonicalCognitiveCodecs.forObjective()
        val objective = CognitiveObjective(
            statement = "Measure a sample",
            domain = "physics",
            successCriteria = listOf(ObjectiveCriterion("accuracy", "Within tolerance")),
            createdAt = now
        )
        assertMismatch(objectiveCodec, objective.id, objective, objective.copy(revision = 3))

        val intentionCodec = CanonicalCognitiveCodecs.forIntention()
        val intention = CognitiveIntention(
            intendedAction = "Review the measurement",
            createdAt = now
        )
        assertMismatch(intentionCodec, intention.id, intention, intention.copy(revision = 3))
    }

    @Test
    public fun replaceWithRevisionRejectsCreationSemanticsForExistingRecords(): Unit {
        val store = newStore()
        val original = claim("Existing statement")
        val first = revision(original.id, 1)
        store.transaction {
            put(original.id, claimCodec, original)
            appendRevision(first)
        }
        val updated = original.copy(statement = "Must not be written", revision = 2)
        assertFailsWith<IllegalArgumentException> {
            store.transaction {
                replaceWithRevision(original.id, claimCodec, updated, revision(original.id, 1))
            }
        }
        assertFailsWith<IllegalArgumentException> {
            store.transaction {
                replaceWithRevision(
                    original.id,
                    claimCodec,
                    updated,
                    revision(original.id, 2, first.id).copy(changeKind = RevisionChangeKind.CREATED)
                )
            }
        }
        assertEquals(original, store.read(original.id, claimCodec))
        assertEquals(listOf(first), store.readAllForTest(revisionCodec).sortedBy { it.revisionNumber })
    }

    @Test
    public fun projectionInvalidationCanBeAcknowledgedOnlyInItsOwnTransaction(): Unit {
        val store = newStore()
        val value = claim()
        store.transaction { put(value.id, claimCodec, value) }
        store.transaction {
            erase(value.id, emptySet(), now, CanonicalErasureReason.OTHER)
        }
        assertTrue(store.exportBackup(now).invalidations.any { it.subjectId == value.id })
        store.transaction { acknowledgeProjectionInvalidation(value.id) }
        assertFalse(store.exportBackup(now).invalidations.any { it.subjectId == value.id })
    }

    private fun <T : Any> InMemoryTransactionalCognitiveCanonicalStore.readAllForTest(
        codec: CanonicalCognitiveCodec<T>
    ): List<T> = transaction { readAll(codec) }
}
