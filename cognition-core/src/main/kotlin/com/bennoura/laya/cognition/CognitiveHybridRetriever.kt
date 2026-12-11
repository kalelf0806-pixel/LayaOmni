package com.bennoura.laya.cognition

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import java.text.Normalizer
import kotlin.math.sqrt

/** Immutable metadata and vector payload for one derived embedding projection. */
public class VectorEmbeddingRecord(
    public val subjectId: CognitiveId,
    public val contentFingerprint: String,
    public val encoderId: String,
    public val encoderVersion: String,
    public val dimension: Int,
    vector: FloatArray
) {
    private val vectorData: FloatArray = vector.copyOf()
    public val vector: FloatArray
        get() = vectorData.copyOf()

    init {
        require(contentFingerprint.matches(Regex("[0-9a-f]{64}"))) {
            "Embedding content fingerprint must be lowercase SHA-256"
        }
        require(encoderId.isNotBlank() && encoderVersion.isNotBlank()) {
            "Embedding encoder identity and version are required"
        }
        require(dimension > 0 && vectorData.size == dimension) {
            "Embedding vector length must equal its declared positive dimension"
        }
        require(vectorData.all { it.isFinite() }) {
            "Embedding vectors cannot contain NaN or Infinity"
        }
    }

    override fun equals(other: Any?): Boolean =
        other is VectorEmbeddingRecord &&
            subjectId == other.subjectId &&
            contentFingerprint == other.contentFingerprint &&
            encoderId == other.encoderId &&
            encoderVersion == other.encoderVersion &&
            dimension == other.dimension &&
            vectorData.contentEquals(other.vectorData)

    override fun hashCode(): Int {
        var result = subjectId.hashCode()
        result = 31 * result + contentFingerprint.hashCode()
        result = 31 * result + encoderId.hashCode()
        result = 31 * result + encoderVersion.hashCode()
        result = 31 * result + dimension
        result = 31 * result + vectorData.contentHashCode()
        return result
    }
}

/** Current canonical revision and its independently supplied lexical/concept projections. */
public data class CognitiveRetrievalDocument(
    public val subjectId: CognitiveId,
    public val canonicalEncodedContent: String,
    public val lexicalText: String,
    public val conceptIds: Set<CognitiveId> = emptySet(),
    private val canonicalContentFingerprint: String? = null
) {
    init {
        require(canonicalEncodedContent.isNotBlank()) {
            "Canonical encoded content is required to fingerprint the current revision"
        }
    }

    public val contentFingerprint: String
        get() = canonicalContentFingerprint ?: CognitiveContentFingerprint.sha256(canonicalEncodedContent)

    init {
        require(canonicalContentFingerprint == null ||
            canonicalContentFingerprint.matches(Regex("[0-9a-f]{64}"))) {
            "Canonical record fingerprint must be lowercase SHA-256"
        }
    }

    public companion object {
        /** Builds a retrieval projection from the exact canonical codec output and its digest. */
        public fun fromCanonicalEncodedRecord(
            subjectId: CognitiveId,
            encodedRecord: CanonicalEncodedRecord,
            lexicalText: String,
            conceptIds: Set<CognitiveId> = emptySet()
        ): CognitiveRetrievalDocument = CognitiveRetrievalDocument(
            subjectId = subjectId,
            canonicalEncodedContent = encodedRecord.json,
            lexicalText = lexicalText,
            conceptIds = conceptIds,
            canonicalContentFingerprint = encodedRecord.sha256
        )
    }
}

/** Requested vector family; every field is checked before a vector participates in ranking. */
public data class VectorEncoderPolicy(
    public val encoderId: String,
    public val encoderVersion: String,
    public val dimension: Int
) {
    init {
        require(encoderId.isNotBlank() && encoderVersion.isNotBlank())
        require(dimension > 0)
    }
}

/** Adapter contract for a query embedder; implementations live outside cognition-core. */
public interface CognitiveQueryEmbedder {
    public val encoderId: String
    public val encoderVersion: String
    public val dimension: Int
    public fun embed(query: String): FloatArray
}

public enum class CognitiveRetrievalMode {
    HYBRID_VECTOR_AND_SEPARATE_TEXT_SIGNALS,
    DEGRADED_LEXICAL_ONLY
}

public enum class VectorExclusionReason {
    SUBJECT_NOT_IN_CURRENT_INDEX,
    STALE_CONTENT_FINGERPRINT,
    ENCODER_ID_MISMATCH,
    ENCODER_VERSION_MISMATCH,
    DIMENSION_MISMATCH,
    DUPLICATE_SUBJECT_VECTOR,
    ZERO_NORM_VECTOR
}

public enum class RetrievalFallbackReason {
    NO_EMBEDDER,
    EMBEDDER_POLICY_MISMATCH,
    EMBEDDER_FAILURE,
    INVALID_QUERY_VECTOR,
    NO_VECTOR_RECORDS,
    NO_COMPATIBLE_VECTOR_RECORDS,
    ZERO_NORM_QUERY_VECTOR
}

public data class ExcludedVectorDiagnostic(
    public val subjectId: CognitiveId,
    public val reason: VectorExclusionReason,
    public val detail: String
)

public data class CognitiveRetrievalHit(
    public val subjectId: CognitiveId,
    public val cosineSimilarity: Double?,
    public val lexicalScore: Double,
    public val conceptualScore: Double
)

public data class CognitiveHybridRetrievalReport(
    public val mode: CognitiveRetrievalMode,
    public val fallbackReason: RetrievalFallbackReason?,
    public val hits: List<CognitiveRetrievalHit>,
    public val excludedVectors: List<ExcludedVectorDiagnostic>,
    public val compatibleVectorCount: Int,
    public val comparedVectorCount: Int
)

/** SHA-256 of the exact canonical UTF-8 payload supplied for the current revision. */
public object CognitiveContentFingerprint {
    public fun sha256(canonicalEncodedContent: String): String =
        HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256")
                .digest(canonicalEncodedContent.toByteArray(StandardCharsets.UTF_8))
        )
}

/**
 * Deterministic hybrid retriever.
 *
 * Cosine similarity is computed over every compatible vector in the supplied index, not merely
 * over lexical candidates. Lexical and conceptual coverage remain separate dimensions. In hybrid
 * mode the documented order is cosine, then lexical, then conceptual, then stable subject ID.
 * In degraded mode the order is lexical, conceptual, then stable subject ID.
 */
public class CognitiveHybridRetriever(
    private val config: CognitiveHybridRetrieverConfig = CognitiveHybridRetrieverConfig()
) {
    public fun retrieve(
        query: String,
        documents: List<CognitiveRetrievalDocument>,
        embeddings: List<VectorEmbeddingRecord>,
        encoderPolicy: VectorEncoderPolicy,
        embedder: CognitiveQueryEmbedder?,
        queryConceptIds: Set<CognitiveId> = emptySet(),
        limit: Int = config.defaultLimit
    ): CognitiveHybridRetrievalReport {
        require(query.isNotBlank()) { "Retrieval query must not be blank" }
        require(limit in 1..config.maximumLimit) {
            "Retrieval limit exceeds the configured maximum of " + config.maximumLimit
        }
        require(documents.map { it.subjectId }.distinct().size == documents.size) {
            "Current retrieval documents must have unique subject IDs"
        }

        val documentsById = documents.associateBy { it.subjectId }
        val excluded = mutableListOf<ExcludedVectorDiagnostic>()
        var fallbackReason: RetrievalFallbackReason? = null

        if (embeddings.isEmpty()) fallbackReason = RetrievalFallbackReason.NO_VECTOR_RECORDS
        if (embedder == null) fallbackReason = fallbackReason ?: RetrievalFallbackReason.NO_EMBEDDER

        var queryVector: FloatArray? = null
        if (embedder != null) {
            if (embedder.encoderId != encoderPolicy.encoderId ||
                embedder.encoderVersion != encoderPolicy.encoderVersion ||
                embedder.dimension != encoderPolicy.dimension
            ) {
                fallbackReason = RetrievalFallbackReason.EMBEDDER_POLICY_MISMATCH
            } else {
                queryVector = try {
                    embedder.embed(query)
                } catch (_: RuntimeException) {
                    fallbackReason = RetrievalFallbackReason.EMBEDDER_FAILURE
                    null
                }
                if (queryVector != null &&
                    (queryVector.size != encoderPolicy.dimension || queryVector.any { !it.isFinite() })
                ) {
                    fallbackReason = RetrievalFallbackReason.INVALID_QUERY_VECTOR
                    queryVector = null
                }
                if (queryVector != null && norm(queryVector) == 0.0) {
                    fallbackReason = RetrievalFallbackReason.ZERO_NORM_QUERY_VECTOR
                    queryVector = null
                }
            }
        }

        val duplicateIds = embeddings.groupBy { it.subjectId }
            .filterValues { it.size > 1 }.keys
        val compatible = mutableListOf<VectorEmbeddingRecord>()
        embeddings.forEach { record ->
            val reason = when {
                record.subjectId in duplicateIds -> VectorExclusionReason.DUPLICATE_SUBJECT_VECTOR
                record.subjectId !in documentsById -> VectorExclusionReason.SUBJECT_NOT_IN_CURRENT_INDEX
                record.contentFingerprint != documentsById.getValue(record.subjectId).contentFingerprint ->
                    VectorExclusionReason.STALE_CONTENT_FINGERPRINT
                record.encoderId != encoderPolicy.encoderId -> VectorExclusionReason.ENCODER_ID_MISMATCH
                record.encoderVersion != encoderPolicy.encoderVersion -> VectorExclusionReason.ENCODER_VERSION_MISMATCH
                record.dimension != encoderPolicy.dimension || record.vector.size != encoderPolicy.dimension ->
                    VectorExclusionReason.DIMENSION_MISMATCH
                norm(record.vector) == 0.0 -> VectorExclusionReason.ZERO_NORM_VECTOR
                else -> null
            }
            if (reason == null) compatible += record
            else excluded += ExcludedVectorDiagnostic(
                subjectId = record.subjectId,
                reason = reason,
                detail = diagnosticDetail(reason, record, encoderPolicy)
            )
        }

        if (compatible.isEmpty() && embeddings.isNotEmpty()) {
            fallbackReason = fallbackReason ?: RetrievalFallbackReason.NO_COMPATIBLE_VECTOR_RECORDS
        }
        if (queryVector == null && fallbackReason == null) {
            fallbackReason = RetrievalFallbackReason.NO_EMBEDDER
        }

        val vectorScores = if (queryVector != null && fallbackReason == null) {
            compatible.associate { it.subjectId to cosine(queryVector, it.vector) }
        } else emptyMap()

        val queryTerms = tokenize(query)
        val hits = documents.map { document ->
            val documentTerms = tokenize(document.lexicalText)
            val lexical = coverage(queryTerms, documentTerms)
            val conceptual = coverage(queryConceptIds, document.conceptIds)
            CognitiveRetrievalHit(
                subjectId = document.subjectId,
                cosineSimilarity = vectorScores[document.subjectId],
                lexicalScore = lexical,
                conceptualScore = conceptual
            )
        }

        val hybrid = vectorScores.isNotEmpty()
        val sorted = if (hybrid) {
            hits.sortedWith(
                compareByDescending<CognitiveRetrievalHit> { it.cosineSimilarity ?: Double.NEGATIVE_INFINITY }
                    .thenByDescending { it.lexicalScore }
                    .thenByDescending { it.conceptualScore }
                    .thenBy { it.subjectId.value }
            )
        } else {
            hits.sortedWith(
                compareByDescending<CognitiveRetrievalHit> { it.lexicalScore }
                    .thenByDescending { it.conceptualScore }
                    .thenBy { it.subjectId.value }
            )
        }

        return CognitiveHybridRetrievalReport(
            mode = if (hybrid) CognitiveRetrievalMode.HYBRID_VECTOR_AND_SEPARATE_TEXT_SIGNALS
            else CognitiveRetrievalMode.DEGRADED_LEXICAL_ONLY,
            fallbackReason = if (hybrid) null else fallbackReason ?: RetrievalFallbackReason.NO_COMPATIBLE_VECTOR_RECORDS,
            hits = sorted.take(limit),
            excludedVectors = excluded.sortedWith(
                compareBy<ExcludedVectorDiagnostic> { it.subjectId.value }.thenBy { it.reason.name }
            ),
            compatibleVectorCount = compatible.size,
            comparedVectorCount = vectorScores.size
        )
    }

    private fun diagnosticDetail(
        reason: VectorExclusionReason,
        record: VectorEmbeddingRecord,
        policy: VectorEncoderPolicy
    ): String = when (reason) {
        VectorExclusionReason.SUBJECT_NOT_IN_CURRENT_INDEX -> "No current canonical document exists for this subject"
        VectorExclusionReason.STALE_CONTENT_FINGERPRINT -> "Embedding fingerprint differs from the current canonical revision"
        VectorExclusionReason.ENCODER_ID_MISMATCH -> "Expected encoder ${policy.encoderId}, received ${record.encoderId}"
        VectorExclusionReason.ENCODER_VERSION_MISMATCH ->
            "Expected encoder version ${policy.encoderVersion}, received ${record.encoderVersion}"
        VectorExclusionReason.DIMENSION_MISMATCH ->
            "Expected dimension ${policy.dimension}, received ${record.dimension}"
        VectorExclusionReason.DUPLICATE_SUBJECT_VECTOR -> "More than one embedding record exists for this subject"
        VectorExclusionReason.ZERO_NORM_VECTOR -> "Zero-norm vectors cannot be compared by cosine similarity"
    }

    private fun tokenize(value: String): Set<String> {
        val normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        return TOKEN_PATTERN.findAll(normalized).map { it.value }.toSortedSet()
    }

    private fun <T> coverage(queryValues: Set<T>, documentValues: Set<T>): Double {
        if (queryValues.isEmpty()) return 0.0
        return queryValues.count { it in documentValues }.toDouble() / queryValues.size.toDouble()
    }

    private fun norm(vector: FloatArray): Double {
        var sum = 0.0
        vector.forEach { value -> sum += value.toDouble() * value.toDouble() }
        return sqrt(sum)
    }

    private fun cosine(first: FloatArray, second: FloatArray): Double {
        var dot = 0.0
        var firstSquared = 0.0
        var secondSquared = 0.0
        for (index in first.indices) {
            val a = first[index].toDouble()
            val b = second[index].toDouble()
            dot += a * b
            firstSquared += a * a
            secondSquared += b * b
        }
        if (firstSquared == 0.0 || secondSquared == 0.0) return 0.0
        return dot / (sqrt(firstSquared) * sqrt(secondSquared))
    }

    private companion object {
        val TOKEN_PATTERN: Regex = Regex("[\\p{L}\\p{N}]+")
    }
}
