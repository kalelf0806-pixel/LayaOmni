package com.bennoura.laya.cognition

import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LegacyVaultComparativeEvaluatorTest {
    private val evaluator = LegacyVaultComparativeEvaluator(
        LegacyMemoryTraceMapper(ZoneId.of("Europe/Paris"))
    )

    private fun row(
        rowId: Long,
        traceId: String,
        createdAt: String = "2026-01-15 11:30",
        contenu: String = "Une affirmation historique.",
        domaine: String = "Histoire",
        entites: String = "château, archive",
        motsCles: String = "patrimoine",
        liensAssoc: String = "",
        statut: String = "ACTIF",
        valence: Int = 3,
        sourceRef: String = "legacy://source/1"
    ) = LegacyMemoryTraceInput(
        rowId, traceId, createdAt, domaine, entites, motsCles,
        liensAssoc, statut, valence, sourceRef, contenu
    )

    @Test
    fun mixedDatasetCountsProjectionsQuarantineSourcesAndConcepts() {
        val normal = row(1, "normal-0001", contenu = "Le château date du XVIIIe siècle.")
        val duplicate = row(2, "duplicate-01", contenu = "Trace répétée.")
        val exactDuplicate = duplicate.copy(rowId = 3)
        val collisionA = row(4, "collision-1", contenu = "Version A.")
        val collisionB = collisionA.copy(rowId = 5, contenu = "Version B.")
        val empty = row(6, "empty-00001", contenu = " ", sourceRef = "")
        val invalidDate = row(7, "invalid-001", createdAt = "2026-02-31 10:00")
        val special = row(
            8, "special-0001",
            contenu = "Échantillon « spécial » — l’eau & le sol < 7 pH.",
            entites = "œuvre, façade; « pierre »",
            motsCles = "géologie|αβγ",
            sourceRef = ""
        )

        val report = evaluator.evaluate(
            listOf(normal, duplicate, exactDuplicate, collisionA, collisionB, empty, invalidDate, special)
        )

        assertEquals(8, report.tracesRead)
        assertEquals(3, report.claimsProjected)
        assertEquals(5, report.quarantinedCount)
        assertEquals(2, report.unknownSourceCount)
        assertEquals(2, report.unverifiedSourceReferenceCount)
        assertEquals(14, report.conceptCandidatesExtracted)
        assertEquals(3, report.traceResults.count { it.claimProjected })
        assertTrue(report.allCanonicalChecksLossless)
        assertTrue(report.canonicalVerifications.all { it.canonicalSha256.matches(Regex("[0-9a-f]{64}")) })
        assertEquals(
            setOf(
                LegacyQuarantineCategory.EXACT_DUPLICATE,
                LegacyQuarantineCategory.DIVERGENT_ID_COLLISION,
                LegacyQuarantineCategory.EMPTY_CONTENT,
                LegacyQuarantineCategory.INVALID_TIMESTAMP
            ),
            report.quarantinedRecords.map { it.category }.toSet()
        )
    }

    @Test
    fun exactDuplicateTraceIdsKeepOneProjectionAndQuarantineTheAdditionalRow() {
        val first = row(10, "same-trace", contenu = "Identique", statut = "ACTIF", valence = 2)
        val second = first.copy(rowId = 11)

        val report = evaluator.evaluate(listOf(first, second))

        assertEquals(2, report.tracesRead)
        assertEquals(1, report.claimsProjected)
        val duplicate = report.quarantinedRecords.single()
        assertEquals(11L, duplicate.legacyRowId)
        assertEquals(LegacyQuarantineCategory.EXACT_DUPLICATE, duplicate.category)
        assertEquals(QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC, duplicate.disposition)
    }

    @Test
    fun divergentTraceIdCollisionQuarantinesEveryConflictingRow() {
        val first = row(20, "collision-x", contenu = "Contenu initial.")
        val second = first.copy(rowId = 21, contenu = "Contenu modifié.")

        val report = evaluator.evaluate(listOf(first, second))

        assertEquals(0, report.claimsProjected)
        assertEquals(2, report.quarantinedCount)
        assertTrue(report.quarantinedRecords.all {
            it.category == LegacyQuarantineCategory.DIVERGENT_ID_COLLISION &&
                it.disposition == QuarantineDisposition.REQUIRES_HUMAN_REVIEW
        })
        assertTrue(report.canonicalVerifications.isEmpty())
    }

    @Test
    fun exactDuplicatesOfInvalidRepresentativeInheritItsQuarantineCategory() {
        val invalidRepresentative = row(
            70, "same-invalid-time", createdAt = "2026-02-31 10:00"
        )
        val invalidCopy = invalidRepresentative.copy(rowId = 71)

        val report = evaluator.evaluate(listOf(invalidRepresentative, invalidCopy))

        assertEquals(0, report.claimsProjected)
        assertEquals(2, report.quarantinedCount)
        assertTrue(report.quarantinedRecords.all {
            it.category == LegacyQuarantineCategory.INVALID_TIMESTAMP &&
                it.disposition == QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC
        })
        assertTrue(report.quarantinedRecords.none {
            it.category == LegacyQuarantineCategory.EXACT_DUPLICATE
        })
        assertTrue(report.quarantinedRecords.any { it.legacyRowId == 71L && it.diagnostic.contains("INVALID_TIMESTAMP") })
    }

    @Test
    fun canonicalRoundTripsVerifyIdentityContentAndSha256ForEveryProjectedObject() {
        val report = evaluator.evaluate(
            listOf(row(30, "roundtrip-001", contenu = "Texte avec accents : é, œ, — et symboles & < >."))
        )

        assertEquals(1, report.claimsProjected)
        assertTrue(report.canonicalVerifications.any { it.objectType == "cognitive-claim" })
        assertTrue(report.canonicalVerifications.any { it.objectType == "cognitive-source" })
        assertTrue(report.canonicalVerifications.any { it.objectType == "cognitive-temporal-record" })
        assertTrue(report.canonicalVerifications.any { it.objectType == "cognitive-concept" })
        assertTrue(report.canonicalVerifications.all { it.lossless })
    }

    @Test
    fun emptyContentIsQuarantinedAndDoesNotProduceClaimOrTemporalObject() {
        val report = evaluator.evaluate(
            listOf(row(40, "empty-only", contenu = "", sourceRef = ""))
        )

        assertEquals(0, report.claimsProjected)
        assertEquals(1, report.quarantinedCount)
        assertEquals(LegacyQuarantineCategory.EMPTY_CONTENT, report.quarantinedRecords.single().category)
        assertEquals(QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC, report.quarantinedRecords.single().disposition)
        assertEquals(1, report.unknownSourceCount)
        assertTrue(report.canonicalVerifications.none {
            it.objectType == "cognitive-claim" ||
                it.objectType == "cognitive-temporal-record"
        })

        val fullyEmpty = evaluator.evaluate(
            listOf(row(41, "fully-empty", contenu = "", sourceRef = "", entites = "", motsCles = ""))
        )
        assertEquals(0, fullyEmpty.claimsProjected)
        assertTrue(fullyEmpty.canonicalVerifications.isEmpty())
    }

    @Test
    fun invalidTimestampIsQuarantinedWithoutProducingCanonicalProjection() {
        val report = evaluator.evaluate(
            listOf(row(50, "bad-time-01", createdAt = "2026-03-29 02:30"))
        )

        assertEquals(0, report.claimsProjected)
        assertEquals(LegacyQuarantineCategory.INVALID_TIMESTAMP, report.quarantinedRecords.single().category)
        assertTrue(report.quarantinedRecords.single().diagnostic.contains("createdAt"))
        assertTrue(report.canonicalVerifications.isEmpty())
    }

    @Test
    fun exactDuplicateIsPurgeEligibleOnlyWithConsolidationAuthorizationAndAnonymousAudit() {
        val context = QuarantineDecisionContext(
            canonicalDuplicateConfirmed = true,
            erasureAuthorized = true,
            anonymousAuditRecorded = true
        )

        assertEquals(
            QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC,
            CorruptOrEmptyRecordQuarantine.decide(
                LegacyQuarantineCategory.EXACT_DUPLICATE,
                context.copy(canonicalDuplicateConfirmed = false)
            )
        )
        assertEquals(
            QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC,
            CorruptOrEmptyRecordQuarantine.decide(
                LegacyQuarantineCategory.EXACT_DUPLICATE,
                context.copy(anonymousAuditRecorded = false)
            )
        )
        assertEquals(
            QuarantineDisposition.ELIGIBLE_FOR_PURGE_WITH_AUDIT,
            CorruptOrEmptyRecordQuarantine.decide(LegacyQuarantineCategory.EXACT_DUPLICATE, context)
        )
    }

    @Test
    fun emptyRecordRequiresNoRecoverableMetadataAuthorizationAndAuditBeforeEligibility() {
        val authorized = QuarantineDecisionContext(
            noRecoverableMetadata = true,
            erasureAuthorized = true,
            anonymousAuditRecorded = true
        )
        assertEquals(
            QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC,
            CorruptOrEmptyRecordQuarantine.decide(
                LegacyQuarantineCategory.EMPTY_CONTENT,
                authorized.copy(noRecoverableMetadata = false)
            )
        )
        assertEquals(
            QuarantineDisposition.ELIGIBLE_FOR_PURGE_WITH_AUDIT,
            CorruptOrEmptyRecordQuarantine.decide(LegacyQuarantineCategory.EMPTY_CONTENT, authorized)
        )
    }

    @Test
    fun corruptEncodingAndInvalidTimestampRemainForDiagnosticsAndCollisionNeedsHumanReview() {
        assertEquals(
            QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC,
            CorruptOrEmptyRecordQuarantine.decide(LegacyQuarantineCategory.CORRUPT_ENCODING)
        )
        assertEquals(
            QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC,
            CorruptOrEmptyRecordQuarantine.decide(LegacyQuarantineCategory.INVALID_TIMESTAMP)
        )
        assertEquals(
            QuarantineDisposition.REQUIRES_HUMAN_REVIEW,
            CorruptOrEmptyRecordQuarantine.decide(LegacyQuarantineCategory.DIVERGENT_ID_COLLISION)
        )
    }

    @Test
    fun reportAndQuarantineAreDeterministicAcrossRepeatedReads() {
        val input = listOf(
            row(60, "stable-0001"),
            row(61, "stable-0002", contenu = " "),
            row(62, "stable-0003", createdAt = "bad timestamp")
        )

        val first = evaluator.evaluate(input)
        val second = evaluator.evaluate(input)

        assertEquals(first, second)
        assertFalse(first.quarantinedRecords.any {
            it.disposition == QuarantineDisposition.ELIGIBLE_FOR_PURGE_WITH_AUDIT
        })
    }
}
