package com.bennoura.laya.cognition

import kotlinx.serialization.SerializationException

public enum class LegacyQuarantineCategory {
    EMPTY_CONTENT,
    INVALID_TIMESTAMP,
    EXACT_DUPLICATE,
    DIVERGENT_ID_COLLISION,
    CORRUPT_ENCODING
}

public enum class QuarantineDisposition {
    RETAIN_FOR_DIAGNOSTIC,
    ELIGIBLE_FOR_PURGE_WITH_AUDIT,
    REQUIRES_HUMAN_REVIEW
}

/** Explicit evidence required before a quarantined row can even become purge-eligible. */
public data class QuarantineDecisionContext(
    val canonicalDuplicateConfirmed: Boolean = false,
    val noRecoverableMetadata: Boolean = false,
    val erasureAuthorized: Boolean = false,
    val anonymousAuditRecorded: Boolean = false
)

/** A quarantined row is retained as a diagnostic record; this model never deletes it. */
public data class QuarantinedLegacyRecord(
    val legacyTraceId: String,
    val legacyRowId: Long,
    val category: LegacyQuarantineCategory,
    val diagnostic: String,
    val disposition: QuarantineDisposition
) {
    init {
        require(legacyTraceId.isNotBlank())
        require(diagnostic.isNotBlank())
    }
}

/**
 * Deterministic disposition policy. ELIGIBLE_FOR_PURGE_WITH_AUDIT is only an
 * eligibility result; this class has no purge operation and cannot erase data.
 */
public object CorruptOrEmptyRecordQuarantine {
    public fun decide(
        category: LegacyQuarantineCategory,
        context: QuarantineDecisionContext = QuarantineDecisionContext()
    ): QuarantineDisposition {
        if (category == LegacyQuarantineCategory.DIVERGENT_ID_COLLISION) {
            return QuarantineDisposition.REQUIRES_HUMAN_REVIEW
        }
        val hasErasureAuthorityAndAudit =
            context.erasureAuthorized && context.anonymousAuditRecorded
        return when (category) {
            LegacyQuarantineCategory.EXACT_DUPLICATE ->
                if (context.canonicalDuplicateConfirmed && hasErasureAuthorityAndAudit) {
                    QuarantineDisposition.ELIGIBLE_FOR_PURGE_WITH_AUDIT
                } else {
                    QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC
                }
            LegacyQuarantineCategory.EMPTY_CONTENT ->
                if (context.noRecoverableMetadata && hasErasureAuthorityAndAudit) {
                    QuarantineDisposition.ELIGIBLE_FOR_PURGE_WITH_AUDIT
                } else {
                    QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC
                }
            LegacyQuarantineCategory.INVALID_TIMESTAMP,
            LegacyQuarantineCategory.CORRUPT_ENCODING ->
                QuarantineDisposition.RETAIN_FOR_DIAGNOSTIC
            LegacyQuarantineCategory.DIVERGENT_ID_COLLISION ->
                QuarantineDisposition.REQUIRES_HUMAN_REVIEW
        }
    }

    public fun quarantine(
        trace: LegacyMemoryTraceInput,
        category: LegacyQuarantineCategory,
        diagnostic: String,
        context: QuarantineDecisionContext = QuarantineDecisionContext()
    ): QuarantinedLegacyRecord = QuarantinedLegacyRecord(
        legacyTraceId = trace.traceId,
        legacyRowId = trace.rowId,
        category = category,
        diagnostic = diagnostic,
        disposition = decide(category, context)
    )
}

public data class LegacyCanonicalVerification(
    val legacyTraceId: String,
    val objectType: String,
    val canonicalSha256: String,
    val identifierPreserved: Boolean,
    val contentPreserved: Boolean
) {
    init {
        require(canonicalSha256.matches(Regex("[0-9a-f]{64}")))
    }

    public val lossless: Boolean
        get() = identifierPreserved && contentPreserved
}

public data class LegacyTraceComparativeResult(
    val legacyTraceId: String,
    val legacyRowId: Long,
    val claimProjected: Boolean,
    val sourceAssessment: LegacySourceAssessment?,
    val conceptCandidateCount: Int,
    val canonicalVerifications: List<LegacyCanonicalVerification>
)

public data class LegacyComparativeAuditReport(
    val tracesRead: Int,
    val claimsProjected: Int,
    val quarantinedRecords: List<QuarantinedLegacyRecord>,
    val unknownSourceCount: Int,
    val unverifiedSourceReferenceCount: Int,
    val conceptCandidatesExtracted: Int,
    val canonicalVerifications: List<LegacyCanonicalVerification>,
    val traceResults: List<LegacyTraceComparativeResult>
) {
    init {
        require(tracesRead >= 0 && claimsProjected >= 0)
        require(claimsProjected <= tracesRead)
        require(unknownSourceCount >= 0 && unverifiedSourceReferenceCount >= 0)
        require(conceptCandidatesExtracted >= 0)
    }

    public val quarantinedCount: Int
        get() = quarantinedRecords.size

    public val allCanonicalChecksLossless: Boolean
        get() = canonicalVerifications.all { it.lossless }
}

/**
 * Read-only, deterministic comparative pass over a supplied snapshot of legacy rows.
 * Duplicate/collision classification happens before projection so a divergent
 * traceId is never arbitrarily resolved by input order.
 */
public class LegacyVaultComparativeEvaluator(
    private val mapper: LegacyMemoryTraceMapper
) {
    public fun evaluate(
        traces: List<LegacyMemoryTraceInput>
    ): LegacyComparativeAuditReport {
        val quarantined = mutableListOf<QuarantinedLegacyRecord>()
        val verifications = mutableListOf<LegacyCanonicalVerification>()
        val results = mutableListOf<LegacyTraceComparativeResult>()
        var claimsProjected = 0
        var unknownSources = 0
        var unverifiedSources = 0
        var conceptsExtracted = 0

        val groups = traces.groupBy { it.traceId }
        val blockedRowIds = mutableSetOf<Long>()
        val duplicateRowIds = mutableSetOf<Long>()

        groups.forEach { (traceId, group) ->
            if (group.size > 1) {
                val semanticRows = group.map { it.copy(rowId = 0L) }.distinct()
                if (semanticRows.size == 1) {
                    group.drop(1).forEach { duplicate ->
                        duplicateRowIds.add(duplicate.rowId)
                        quarantined += CorruptOrEmptyRecordQuarantine.quarantine(
                            duplicate,
                            LegacyQuarantineCategory.EXACT_DUPLICATE,
                            "Duplicate traceId '$traceId' has identical legacy content and metadata; rowId differs only as storage identity."
                        )
                    }
                } else {
                    group.forEach { collision ->
                        blockedRowIds.add(collision.rowId)
                        quarantined += CorruptOrEmptyRecordQuarantine.quarantine(
                            collision,
                            LegacyQuarantineCategory.DIVERGENT_ID_COLLISION,
                            "traceId '$traceId' identifies divergent legacy content or metadata; no row was selected as authoritative."
                        )
                    }
                }
            }
        }

        traces.forEach { trace ->
            if (trace.rowId in blockedRowIds || trace.rowId in duplicateRowIds) {
                results += LegacyTraceComparativeResult(
                    trace.traceId, trace.rowId, false, null, 0, emptyList()
                )
                return@forEach
            }

            val projection = try {
                mapper.map(trace)
            } catch (failure: IllegalArgumentException) {
                val category = if (failure.message.orEmpty().contains("createdAt") ||
                    failure.message.orEmpty().contains("timestamp")) {
                    LegacyQuarantineCategory.INVALID_TIMESTAMP
                } else {
                    LegacyQuarantineCategory.CORRUPT_ENCODING
                }
                quarantined += CorruptOrEmptyRecordQuarantine.quarantine(
                    trace, category,
                    "Legacy projection rejected: ${failure::class.java.simpleName}: ${failure.message ?: "no diagnostic"}"
                )
                results += LegacyTraceComparativeResult(
                    trace.traceId, trace.rowId, false, null, 0, emptyList()
                )
                return@forEach
            } catch (failure: RuntimeException) {
                quarantined += CorruptOrEmptyRecordQuarantine.quarantine(
                    trace,
                    LegacyQuarantineCategory.CORRUPT_ENCODING,
                    "Unexpected projection failure: ${failure::class.java.simpleName}: ${failure.message ?: "no diagnostic"}"
                )
                results += LegacyTraceComparativeResult(
                    trace.traceId, trace.rowId, false, null, 0, emptyList()
                )
                return@forEach
            }

            conceptsExtracted += projection.concepts.size
            when (projection.metadata.sourceAssessment) {
                LegacySourceAssessment.UNKNOWN -> unknownSources++
                LegacySourceAssessment.UNVERIFIED_LEGACY_REFERENCE -> unverifiedSources++
                null -> Unit
            }

            if (trace.contenu.isBlank()) {
                quarantined += CorruptOrEmptyRecordQuarantine.quarantine(
                    trace,
                    LegacyQuarantineCategory.EMPTY_CONTENT,
                    "Legacy contenu is blank; no CognitiveClaim can be projected."
                )
            }

            val rowVerifications = mutableListOf<LegacyCanonicalVerification>()
            try {
                projection.claim?.let { claim ->
                    val encoded = CanonicalCognitiveCodecs.forClaim().encode(claim)
                    val decoded = CanonicalCognitiveCodecs.forClaim().decode(encoded.json)
                    rowVerifications += LegacyCanonicalVerification(
                        trace.traceId, "cognitive-claim", encoded.sha256,
                        decoded.id == claim.id,
                        decoded.statement == trace.contenu
                    )
                    if (decoded.id != claim.id || decoded.statement != trace.contenu) {
                        throw IllegalStateException("Canonical claim round-trip lost legacy identity or content.")
                    }
                    claimsProjected++
                }
                projection.source?.let { source ->
                    val codec = CanonicalCognitiveCodecs.forSource()
                    val encoded = codec.encode(source)
                    val decoded = codec.decode(encoded.json)
                    rowVerifications += LegacyCanonicalVerification(
                        trace.traceId, "cognitive-source", encoded.sha256,
                        decoded.id == source.id,
                        decoded.locator == trace.sourceRef
                    )
                    if (decoded.id != source.id || decoded.locator != trace.sourceRef) {
                        throw IllegalStateException("Canonical source round-trip lost identity or locator.")
                    }
                }
                projection.temporal?.let { temporal ->
                    val codec = CanonicalCognitiveCodecs.forTemporalRecord()
                    val encoded = codec.encode(temporal)
                    val decoded = codec.decode(encoded.json)
                    rowVerifications += LegacyCanonicalVerification(
                        trace.traceId, "cognitive-temporal-record", encoded.sha256,
                        decoded.subjectId == temporal.subjectId,
                        decoded.recordedAt == temporal.recordedAt
                    )
                    if (decoded.subjectId != temporal.subjectId ||
                        decoded.recordedAt != temporal.recordedAt) {
                        throw IllegalStateException("Canonical temporal round-trip lost subject identity or recordedAt.")
                    }
                }
                projection.concepts.forEach { candidate ->
                    val codec = CanonicalCognitiveCodecs.forConcept()
                    val encoded = codec.encode(candidate.concept)
                    val decoded = codec.decode(encoded.json)
                    rowVerifications += LegacyCanonicalVerification(
                        trace.traceId, "cognitive-concept", encoded.sha256,
                        decoded.id == candidate.concept.id,
                        decoded.labels["fr"] == candidate.rawValue
                    )
                    if (decoded.id != candidate.concept.id ||
                        decoded.labels["fr"] != candidate.rawValue) {
                        throw IllegalStateException("Canonical concept round-trip lost identity or label.")
                    }
                }
            } catch (failure: RuntimeException) {
                quarantined += CorruptOrEmptyRecordQuarantine.quarantine(
                    trace,
                    LegacyQuarantineCategory.CORRUPT_ENCODING,
                    "Canonical encoding or integrity verification failed: ${failure::class.java.simpleName}: ${failure.message ?: "no diagnostic"}"
                )
                // A partially checked row is not counted as a valid projection.
                claimsProjected -= if (rowVerifications.any { it.objectType == "cognitive-claim" }) 1 else 0
                rowVerifications.clear()
            }

            verifications += rowVerifications
            results += LegacyTraceComparativeResult(
                legacyTraceId = trace.traceId,
                legacyRowId = trace.rowId,
                claimProjected = projection.claim != null &&
                    quarantined.none { it.legacyRowId == trace.rowId &&
                        it.category == LegacyQuarantineCategory.CORRUPT_ENCODING },
                sourceAssessment = projection.metadata.sourceAssessment,
                conceptCandidateCount = projection.concepts.size,
                canonicalVerifications = rowVerifications
            )
        }

        return LegacyComparativeAuditReport(
            tracesRead = traces.size,
            claimsProjected = claimsProjected,
            quarantinedRecords = quarantined,
            unknownSourceCount = unknownSources,
            unverifiedSourceReferenceCount = unverifiedSources,
            conceptCandidatesExtracted = conceptsExtracted,
            canonicalVerifications = verifications,
            traceResults = results
        )
    }
}
