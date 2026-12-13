package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CognitiveKnowledgeTest {
    private val sourceId = CognitiveId.generate()
    private val evidenceId = CognitiveId.generate()

    @Test
    fun sourceRequiresAUsableLocator() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveSource(kind = CognitiveSourceKind.DOCUMENT, locator = " ")
        }
    }

    @Test
    fun measurementRequiresUnitAndFiniteValue() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveEvidence(
                sourceId = sourceId,
                kind = EvidenceKind.MEASUREMENT,
                locator = "sensor/reading/1",
                measuredValue = 12.5
            )
        }
        assertFailsWith<IllegalArgumentException> {
            CognitiveEvidence(
                sourceId = sourceId,
                kind = EvidenceKind.MEASUREMENT,
                locator = "sensor/reading/2",
                measuredValue = Double.NaN,
                unit = "°C"
            )
        }
    }

    @Test
    fun validMeasurementPreservesUnitAndUncertainty() {
        val evidence = CognitiveEvidence(
            sourceId = sourceId,
            kind = EvidenceKind.MEASUREMENT,
            locator = "sensor/reading/3",
            measuredValue = 18.2,
            unit = "°C",
            uncertainty = 0.2
        )

        assertEquals(18.2, evidence.measuredValue)
        assertEquals("°C", evidence.unit)
        assertEquals(0.2, evidence.uncertainty)
    }

    @Test
    fun corroboratedClaimRequiresSupportingEvidence() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveClaim(
                statement = "Water boils at a lower temperature at high altitude.",
                domain = "physics",
                status = EpistemicStatus.CORROBORATED,
                evidence = emptyList(),
                recordedAt = Instant.parse("2026-12-11T00:00:00Z")
            )
        }
    }

    @Test
    fun contestedClaimRequiresContradictingEvidence() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveClaim(
                statement = "The measurement is accurate.",
                domain = "metrology",
                status = EpistemicStatus.CONTESTED,
                evidence = listOf(
                    ClaimEvidenceLink(evidenceId, EvidenceRelation.SUPPORTS)
                ),
                recordedAt = Instant.parse("2026-12-11T00:00:00Z")
            )
        }
    }

    @Test
    fun conceptRejectsMalformedOrRelativeExternalUris() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveConcept(labels = mapOf("fr" to "Concept"), externalUris = mapOf("bad" to "not a URI"))
        }
        assertFailsWith<IllegalArgumentException> {
            CognitiveConcept(labels = mapOf("fr" to "Concept"), externalUris = mapOf("relative" to "/entity/42"))
        }
    }

    @Test
    fun claimRetainsLinkedConceptsScopeExceptionsAndTemporalValidity() {
        val start = Instant.parse("2026-01-01T00:00:00Z")
        val end = Instant.parse("2026-12-31T23:59:59Z")
        val conceptId = CognitiveId.generate()
        val claim = CognitiveClaim(
            statement = "Example proposition with traceable support.",
            domain = "general",
            status = EpistemicStatus.CORROBORATED,
            evidence = listOf(ClaimEvidenceLink(evidenceId, EvidenceRelation.SUPPORTS)),
            conceptIds = listOf(conceptId),
            scope = "Conditions de laboratoire contrôlées",
            exceptions = listOf("Ne s'applique pas aux mélanges"),
            validFrom = start,
            validUntil = end,
            recordedAt = Instant.parse("2026-12-11T00:00:00Z")
        )

        assertEquals(EvidenceRelation.SUPPORTS, claim.evidence.single().relation)
        assertEquals(start, claim.validFrom)
        assertEquals(end, claim.validUntil)
        assertEquals(listOf(conceptId), claim.conceptIds)
        assertEquals("Conditions de laboratoire contrôlées", claim.scope)
        assertEquals(listOf("Ne s'applique pas aux mélanges"), claim.exceptions)
    }

    @Test
    fun claimRejectsBlankScopeExceptionsAndDuplicateConceptReferences() {
        val conceptId = CognitiveId.generate()
        fun claimWith(
            conceptIds: List<CognitiveId> = emptyList(),
            scope: String? = null,
            exceptions: List<String> = emptyList()
        ) = CognitiveClaim(
            statement = "A proposition with validated metadata.",
            domain = "general",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            conceptIds = conceptIds,
            scope = scope,
            exceptions = exceptions,
            recordedAt = Instant.parse("2026-12-11T00:00:00Z")
        )

        assertFailsWith<IllegalArgumentException> { claimWith(scope = "   ") }
        assertFailsWith<IllegalArgumentException> { claimWith(exceptions = listOf("valid", "  ")) }
        assertFailsWith<IllegalArgumentException> {
            claimWith(conceptIds = listOf(conceptId, conceptId))
        }
    }

    @Test
    fun claimRejectsDuplicateEvidenceLinksAndInvertedValidity() {
        assertFailsWith<IllegalArgumentException> {
            CognitiveClaim(
                statement = "A proposition.",
                domain = "general",
                status = EpistemicStatus.HYPOTHESIS,
                evidence = listOf(
                    ClaimEvidenceLink(evidenceId, EvidenceRelation.SUPPORTS),
                    ClaimEvidenceLink(evidenceId, EvidenceRelation.CONTRADICTS)
                ),
                recordedAt = Instant.parse("2026-12-11T00:00:00Z")
            )
        }
        assertFailsWith<IllegalArgumentException> {
            CognitiveClaim(
                statement = "A proposition.",
                domain = "general",
                status = EpistemicStatus.HYPOTHESIS,
                evidence = emptyList(),
                validFrom = Instant.parse("2026-02-01T00:00:00Z"),
                validUntil = Instant.parse("2026-01-01T00:00:00Z"),
                recordedAt = Instant.parse("2026-12-11T00:00:00Z")
            )
        }
    }
}
