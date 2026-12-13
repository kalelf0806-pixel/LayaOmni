package com.bennoura.laya.cognition

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LegacyMemoryTraceMapperTest {
    private val mapper = LegacyMemoryTraceMapper(ZoneId.of("Europe/Paris"))

    private fun trace(
        traceId: String = "a1b2c3d4e5",
        createdAt: String = "2026-01-15 11:30",
        domaine: String = "Géologie",
        entites: String = "granite, quartz; feldspath",
        motsCles: String = "minéralisation|granite",
        liensAssoc: String = "related_to:trace-42",
        statut: String = "CORROBORATED",
        valence: Int = 5,
        sourceRef: String = "source libre / référence-17",
        contenu: String = "Le granite contient du quartz."
    ) = LegacyMemoryTraceInput(
        rowId = 42L,
        traceId = traceId,
        createdAt = createdAt,
        domaine = domaine,
        entites = entites,
        motsCles = motsCles,
        liensAssoc = liensAssoc,
        statut = statut,
        valence = valence,
        sourceRef = sourceRef,
        contenu = contenu
    )

    @Test
    fun mapsRealLegacyRowShapeWithoutChangingItsExternalIdentity() {
        val result = mapper.map(trace())

        assertEquals("a1b2c3d4e5", result.metadata.legacyTraceId)
        assertEquals(42L, result.metadata.legacyRowId)
        assertEquals("CORROBORATED", result.metadata.legacyStatus)
        assertEquals(5, result.metadata.legacyValence)
        assertEquals("related_to:trace-42", result.metadata.legacyLinksAssoc)
        assertEquals("source libre / référence-17", result.metadata.legacySourceRef)
        assertEquals(EpistemicStatus.HYPOTHESIS, assertNotNull(result.claim).status)
        assertTrue(result.claim.evidence.isEmpty())
        assertEquals("Le granite contient du quartz.", result.claim.statement)
    }

    @Test
    fun deterministicIdsRemainStableAcrossIndependentReads() {
        val first = mapper.map(trace())
        val second = LegacyMemoryTraceMapper(ZoneId.of("Europe/Paris")).map(trace())

        assertEquals(first.claim?.id, second.claim?.id)
        assertEquals(first.source?.id, second.source?.id)
        assertEquals(first.temporal?.subjectId, second.temporal?.subjectId)
        assertEquals(first.concepts.map { it.concept.id }, second.concepts.map { it.concept.id })
        assertTrue(first.claim?.id?.value?.let { it.matches(Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) } == true)
    }

    @Test
    fun freeFormSourceReferenceIsPreservedButNeverTrusted() {
        val result = mapper.map(trace(sourceRef = "catalogue interne: page 17"))

        assertEquals(CognitiveSourceKind.UNKNOWN, assertNotNull(result.source).kind)
        assertEquals("catalogue interne: page 17", result.source.locator)
        assertEquals(
            LegacySourceAssessment.UNVERIFIED_LEGACY_REFERENCE,
            result.metadata.sourceAssessment
        )
    }

    @Test
    fun emptySourceReferenceRemainsExplicitlyUnknown() {
        val result = mapper.map(trace(sourceRef = ""))

        assertNull(result.source)
        assertEquals(LegacySourceAssessment.UNKNOWN, result.metadata.sourceAssessment)
        assertEquals(LegacyFieldKnowledge.EMPTY_UNKNOWN, result.metadata.fieldKnowledge["sourceRef"])
    }

    @Test
    fun legacyLocalTimestampUsesInjectedZoneAndDoesNotInventEventOrVerificationTimes() {
        val result = mapper.map(trace(createdAt = "2026-01-15 11:30"))

        val temporal = assertNotNull(result.temporal)
        assertEquals(Instant.parse("2026-01-15T10:30:00Z"), temporal.recordedAt)
        assertNull(temporal.occurredAt)
        assertNull(temporal.acquiredAt)
        assertNull(temporal.lastVerifiedAt)
        assertEquals(temporal.recordedAt, result.claim?.recordedAt)
    }

    @Test
    fun entityAndKeywordTextBecomeDeterministicConceptCandidates() {
        val result = mapper.map(trace())

        assertEquals(
            listOf("granite", "quartz", "feldspath", "minéralisation", "granite"),
            result.concepts.map { it.rawValue }
        )
        assertEquals(
            listOf(LegacyConceptField.ENTITY, LegacyConceptField.ENTITY, LegacyConceptField.ENTITY,
                LegacyConceptField.KEYWORD, LegacyConceptField.KEYWORD),
            result.concepts.map { it.field }
        )
        assertEquals(result.concepts.map { it.concept.id }.distinct().size, result.concepts.size)
        assertEquals(result.concepts.map { it.concept.id }, result.claim?.conceptIds)
        assertEquals(LegacyFieldKnowledge.PRESENT_UNSTRUCTURED, result.metadata.fieldKnowledge["entites"])
        assertTrue(result.metadata.warnings.any { it.contains("free text") })
    }

    @Test
    fun blankContentDoesNotCreateAnInventedClaim() {
        val result = mapper.map(trace(contenu = "  "))

        assertNull(result.claim)
        assertEquals(LegacyFieldKnowledge.ABSENT_OR_UNRECOVERABLE, result.metadata.fieldKnowledge["occurredAt"])
        assertTrue(result.metadata.warnings.any { it.contains("no CognitiveClaim") })
    }

    @Test
    fun blankContentDoesNotCreateAnOrphanTemporalRecord() {
        val result = mapper.map(trace(contenu = " ", sourceRef = "source://legacy/42"))

        assertNull(result.claim)
        assertNotNull(result.source)
        assertNull(result.temporal)
    }

    @Test
    fun malformedOrDstAmbiguousLegacyTimestampsAreRejectedExplicitly() {
        assertFailsWith<IllegalArgumentException> {
            mapper.map(trace(createdAt = "2026-02-31 11:30"))
        }
        assertFailsWith<IllegalArgumentException> {
            mapper.map(trace(createdAt = "2026-10-25 02:30"))
        }
        assertFailsWith<IllegalArgumentException> {
            mapper.map(trace(createdAt = "2026-03-29 02:30"))
        }
    }

    @Test
    fun emptyLegacyEntityAndKeywordFieldsAreMarkedUnknown() {
        val result = mapper.map(trace(entites = "", motsCles = ""))

        assertTrue(result.concepts.isEmpty())
        assertEquals(LegacyFieldKnowledge.EMPTY_UNKNOWN, result.metadata.fieldKnowledge["entites"])
        assertEquals(LegacyFieldKnowledge.EMPTY_UNKNOWN, result.metadata.fieldKnowledge["motsCles"])
    }
}
