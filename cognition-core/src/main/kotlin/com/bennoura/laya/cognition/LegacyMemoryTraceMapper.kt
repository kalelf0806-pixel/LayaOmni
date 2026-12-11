package com.bennoura.laya.cognition

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.util.Locale
import java.util.UUID

/** Raw, platform-independent representation of the historical MemoryTrace row. */
public data class LegacyMemoryTraceInput(
    val rowId: Long,
    val traceId: String,
    val createdAt: String,
    val domaine: String,
    val entites: String,
    val motsCles: String,
    val liensAssoc: String,
    val statut: String,
    val valence: Int,
    val sourceRef: String,
    val contenu: String
) {
    init {
        require(traceId.isNotBlank()) { "A legacy trace must retain a non-blank traceId" }
    }
}

public enum class LegacyFieldKnowledge {
    PRESENT_UNSTRUCTURED,
    EMPTY_UNKNOWN,
    ABSENT_OR_UNRECOVERABLE
}

public enum class LegacySourceAssessment {
    UNVERIFIED_LEGACY_REFERENCE,
    UNKNOWN
}

public enum class LegacyConceptField {
    ENTITY,
    KEYWORD
}

/** A concept candidate retains the exact legacy token from which its label was made. */
public data class LegacyConceptCandidate(
    val field: LegacyConceptField,
    val rawValue: String,
    val concept: CognitiveConcept
)

/**
 * Migration-only metadata. Legacy status and valence are deliberately not
 * translated into epistemic status, confidence, authority, or truth values.
 */
public data class LegacyMemoryTraceMetadata(
    val legacyTraceId: String,
    val legacyRowId: Long,
    val legacyStatus: String,
    val legacyValence: Int,
    val legacyLinksAssoc: String,
    val legacySourceRef: String,
    val sourceAssessment: LegacySourceAssessment,
    val fieldKnowledge: Map<String, LegacyFieldKnowledge>,
    val warnings: List<String>
)

/** Non-destructive projection: no database, journal, embedding, or source row is modified. */
public data class LegacyMemoryTraceProjection(
    val claim: CognitiveClaim?,
    val source: CognitiveSource?,
    val temporal: CognitiveTemporalRecord?,
    val concepts: List<LegacyConceptCandidate>,
    val metadata: LegacyMemoryTraceMetadata
)

/**
 * Deterministic, read-only mapper for the legacy FTS MemoryTrace shape.
 *
 * The old createdAt field contains only a local minute timestamp. The caller
 * must inject its historical interpretation zone. Ambiguous or nonexistent
 * local times are rejected rather than silently shifted by DST rules.
 */
public class LegacyMemoryTraceMapper(
    private val zoneId: ZoneId
) {
    public fun map(trace: LegacyMemoryTraceInput): LegacyMemoryTraceProjection {
        val recordedAt = parseLegacyTimestamp(trace.createdAt, zoneId)
        val claimId = deterministicId("claim", trace.traceId)
        val concepts = buildConcepts(trace)
        val claim = if (trace.contenu.isBlank()) {
            null
        } else {
            CognitiveClaim(
                id = claimId,
                statement = trace.contenu,
                domain = trace.domaine.takeIf { it.isNotBlank() } ?: "legacy:unknown-domain",
                status = EpistemicStatus.HYPOTHESIS,
                evidence = emptyList(),
                conceptIds = concepts.map { it.concept.id },
                recordedAt = recordedAt
            )
        }

        val source = trace.sourceRef.takeIf { it.isNotBlank() }?.let { rawReference ->
            CognitiveSource(
                id = deterministicId("source", trace.traceId),
                kind = CognitiveSourceKind.UNKNOWN,
                locator = rawReference
            )
        }

        val fieldKnowledge = linkedMapOf(
            "domaine" to if (trace.domaine.isBlank()) LegacyFieldKnowledge.EMPTY_UNKNOWN
                else LegacyFieldKnowledge.PRESENT_UNSTRUCTURED,
            "entites" to if (trace.entites.isBlank()) LegacyFieldKnowledge.EMPTY_UNKNOWN
                else LegacyFieldKnowledge.PRESENT_UNSTRUCTURED,
            "motsCles" to if (trace.motsCles.isBlank()) LegacyFieldKnowledge.EMPTY_UNKNOWN
                else LegacyFieldKnowledge.PRESENT_UNSTRUCTURED,
            "liensAssoc" to if (trace.liensAssoc.isBlank()) LegacyFieldKnowledge.EMPTY_UNKNOWN
                else LegacyFieldKnowledge.PRESENT_UNSTRUCTURED,
            "sourceRef" to if (trace.sourceRef.isBlank()) LegacyFieldKnowledge.EMPTY_UNKNOWN
                else LegacyFieldKnowledge.PRESENT_UNSTRUCTURED,
            "occurredAt" to LegacyFieldKnowledge.ABSENT_OR_UNRECOVERABLE,
            "acquiredAt" to LegacyFieldKnowledge.ABSENT_OR_UNRECOVERABLE,
            "lastVerifiedAt" to LegacyFieldKnowledge.ABSENT_OR_UNRECOVERABLE
        )
        val warnings = buildList {
            add("Legacy statut and valence are preserved as migration metadata only.")
            add("Legacy entity, keyword and relation fields are free text, not validated structured relations.")
            add("The legacy createdAt timestamp does not identify occurrence or verification time.")
            if (source == null) add("No source reference was supplied; source identity and authority are unknown.")
            if (claim == null) add("The legacy content is blank; no CognitiveClaim was fabricated.")
            if (trace.domaine.isBlank()) add("The legacy domain is blank; the claim uses an explicit unknown-domain sentinel.")
        }

        return LegacyMemoryTraceProjection(
            claim = claim,
            source = source,
            temporal = claim?.let {
                CognitiveTemporalRecord(
                    subjectId = it.id,
                    occurredAt = null,
                    acquiredAt = null,
                    recordedAt = recordedAt,
                    lastVerifiedAt = null
                )
            },
            concepts = concepts,
            metadata = LegacyMemoryTraceMetadata(
                legacyTraceId = trace.traceId,
                legacyRowId = trace.rowId,
                legacyStatus = trace.statut,
                legacyValence = trace.valence,
                legacyLinksAssoc = trace.liensAssoc,
                legacySourceRef = trace.sourceRef,
                sourceAssessment = if (source == null) LegacySourceAssessment.UNKNOWN
                    else LegacySourceAssessment.UNVERIFIED_LEGACY_REFERENCE,
                fieldKnowledge = fieldKnowledge,
                warnings = warnings
            )
        )
    }

    private fun buildConcepts(trace: LegacyMemoryTraceInput): List<LegacyConceptCandidate> = buildList {
        appendConcepts(trace, LegacyConceptField.ENTITY, trace.entites)
        appendConcepts(trace, LegacyConceptField.KEYWORD, trace.motsCles)
    }

    private fun MutableList<LegacyConceptCandidate>.appendConcepts(
        trace: LegacyMemoryTraceInput,
        field: LegacyConceptField,
        rawField: String
    ) {
        val seen = mutableSetOf<String>()
        rawField.split(LEGACY_LIST_SEPARATOR)
            .map(String::trim)
            .filter(String::isNotBlank)
            .forEach { token ->
                val normalized = token.lowercase(Locale.ROOT)
                if (seen.add(normalized)) {
                    add(
                        LegacyConceptCandidate(
                            field = field,
                            rawValue = token,
                            concept = CognitiveConcept(
                                id = deterministicId("concept:${field.name}", "${trace.traceId}:$normalized"),
                                labels = mapOf("fr" to token)
                            )
                        )
                    )
                }
            }
    }

    private fun parseLegacyTimestamp(raw: String, zone: ZoneId) =
        try {
            val local = LocalDateTime.parse(raw, LEGACY_TIMESTAMP_FORMATTER)
            val validOffsets = zone.rules.getValidOffsets(local)
            if (validOffsets.size != 1) {
                throw DateTimeException(
                    "Legacy timestamp '$raw' is ambiguous or invalid in zone '$zone'"
                )
            }
            local.toInstant(validOffsets.single())
        } catch (failure: DateTimeException) {
            throw IllegalArgumentException(
                "Cannot safely interpret legacy createdAt '$raw' in zone '$zone'",
                failure
            )
        }

    private fun deterministicId(kind: String, identity: String): CognitiveId {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(NAMESPACE)
        digest.update(0.toByte())
        digest.update(kind.toByteArray(StandardCharsets.UTF_8))
        digest.update(0.toByte())
        digest.update(identity.toByteArray(StandardCharsets.UTF_8))
        val bytes = digest.digest().copyOf(16)
        // UUID-shaped, name-derived identifier: SHA-256 truncated to 128 bits,
        // with version-5 and RFC-4122 variant bits for canonical UUID tooling.
        bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x50).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
        val buffer = ByteBuffer.wrap(bytes)
        return CognitiveId.parse(UUID(buffer.getLong(), buffer.getLong()).toString())
    }

    private companion object {
        val NAMESPACE: ByteArray =
            "LayaOmni/LegacyMemoryTraceMapper/v1".toByteArray(StandardCharsets.UTF_8)
        val LEGACY_TIMESTAMP_FORMATTER = DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd HH:mm")
            .toFormatter(Locale.FRANCE)
            .withResolverStyle(ResolverStyle.STRICT)
        val LEGACY_LIST_SEPARATOR = Regex("[,;|\\n\\r]+")
    }
}
