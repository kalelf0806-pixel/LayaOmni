package com.bennoura.laya.cognition

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CognitiveHybridRetrieverTest {
    private val retriever = CognitiveHybridRetriever()
    private val policy = VectorEncoderPolicy("encoder-a", "v3", 2)

    private fun document(
        id: CognitiveId,
        canonical: String = """{"payload":"canonical-$id"}""",
        lexical: String = "",
        concepts: Set<CognitiveId> = emptySet()
    ) = CognitiveRetrievalDocument(id, canonical, lexical, concepts)

    private fun vector(
        document: CognitiveRetrievalDocument,
        values: FloatArray = floatArrayOf(1f, 0f),
        encoderId: String = policy.encoderId,
        encoderVersion: String = policy.encoderVersion,
        dimension: Int = policy.dimension
    ) = VectorEmbeddingRecord(
        subjectId = document.subjectId,
        contentFingerprint = document.contentFingerprint,
        encoderId = encoderId,
        encoderVersion = encoderVersion,
        dimension = dimension,
        vector = values
    )

    private fun embedder(values: FloatArray = floatArrayOf(1f, 0f)): CognitiveQueryEmbedder =
        object : CognitiveQueryEmbedder {
            override val encoderId: String = policy.encoderId
            override val encoderVersion: String = policy.encoderVersion
            override val dimension: Int = policy.dimension
            override fun embed(query: String): FloatArray = values.copyOf()
        }

    @Test
    fun fingerprintIsSha256OfExactCanonicalEncodedContent() {
        val content = """{"a":1,"b":"é"}"""
        val document = document(CognitiveId.generate(), canonical = content)

        assertEquals(CognitiveContentFingerprint.sha256(content), document.contentFingerprint)
        assertTrue(document.contentFingerprint.matches(Regex("[0-9a-f]{64}")))
    }

    @Test
    fun canonicalEncodedRecordFactoryReusesCodecSha256WithoutRehashingEnvelopeJson() {
        val concept = CognitiveConcept(
            labels = mapOf("fr" to "Mémoire", "en" to "Memory"),
            externalUris = mapOf("loterre" to "https://loterre.example/concept/memory")
        )
        val encoded = CanonicalCognitiveCodecs.forConcept().encode(concept)
        val document = CognitiveRetrievalDocument.fromCanonicalEncodedRecord(
            subjectId = concept.id,
            encodedRecord = encoded,
            lexicalText = "mémoire memory"
        )

        assertEquals(encoded.json, document.canonicalEncodedContent)
        assertEquals(encoded.sha256, document.contentFingerprint)
        assertTrue(document.contentFingerprint.matches(Regex("[0-9a-f]{64}")))
    }

    @Test
    fun vectorSearchIsGlobalAndFindsSemanticMatchesOutsideLexicalCandidates() {
        val lexicalCandidate = document(CognitiveId.generate(), lexical = "apple fruit")
        val semanticCandidate = document(CognitiveId.generate(), lexical = "unrelated material")
        val report = retriever.retrieve(
            query = "quantum flux",
            documents = listOf(lexicalCandidate, semanticCandidate),
            embeddings = listOf(
                vector(lexicalCandidate, floatArrayOf(0f, 1f)),
                vector(semanticCandidate, floatArrayOf(1f, 0f))
            ),
            encoderPolicy = policy,
            embedder = embedder()
        )

        assertEquals(CognitiveRetrievalMode.HYBRID_VECTOR_AND_SEPARATE_TEXT_SIGNALS, report.mode)
        assertEquals(2, report.comparedVectorCount)
        assertEquals(semanticCandidate.subjectId, report.hits.first().subjectId)
        assertEquals(0.0, report.hits.first().lexicalScore)
        assertEquals(1.0, report.hits.first().cosineSimilarity)
        assertNull(report.fallbackReason)
    }

    @Test
    fun staleFingerprintIsExcludedAndReportedInsteadOfCompared() {
        val current = document(CognitiveId.generate(), canonical = """{"revision":2}""")
        val stale = VectorEmbeddingRecord(
            subjectId = current.subjectId,
            contentFingerprint = CognitiveContentFingerprint.sha256("""{"revision":1}"""),
            encoderId = policy.encoderId,
            encoderVersion = policy.encoderVersion,
            dimension = 2,
            vector = floatArrayOf(1f, 0f)
        )
        val report = retriever.retrieve(
            "revision query", listOf(current), listOf(stale), policy, embedder()
        )

        assertEquals(CognitiveRetrievalMode.DEGRADED_LEXICAL_ONLY, report.mode)
        assertEquals(0, report.comparedVectorCount)
        assertEquals(VectorExclusionReason.STALE_CONTENT_FINGERPRINT, report.excludedVectors.single().reason)
        assertEquals(RetrievalFallbackReason.NO_COMPATIBLE_VECTOR_RECORDS, report.fallbackReason)
    }

    @Test
    fun encoderIdVersionAndDimensionMismatchesAreIndividuallyDiagnosed() {
        val id = CognitiveId.generate()
        val version = CognitiveId.generate()
        val dimension = CognitiveId.generate()
        val docs = listOf(
            document(id), document(version), document(dimension)
        )
        val records = listOf(
            vector(docs[0], encoderId = "encoder-b"),
            vector(docs[1], encoderVersion = "v2"),
            vector(docs[2], values = floatArrayOf(1f, 0f, 0f), dimension = 3)
        )
        val report = retriever.retrieve("anything", docs, records, policy, embedder())

        assertEquals(
            setOf(
                VectorExclusionReason.ENCODER_ID_MISMATCH,
                VectorExclusionReason.ENCODER_VERSION_MISMATCH,
                VectorExclusionReason.DIMENSION_MISMATCH
            ),
            report.excludedVectors.map { it.reason }.toSet()
        )
        assertEquals(RetrievalFallbackReason.NO_COMPATIBLE_VECTOR_RECORDS, report.fallbackReason)
        assertEquals(CognitiveRetrievalMode.DEGRADED_LEXICAL_ONLY, report.mode)
    }

    @Test
    fun embeddingConstructorRejectsNanInfinityAndWrongArrayLength() {
        val id = CognitiveId.generate()
        val fingerprint = "a".repeat(64)

        assertFailsWith<IllegalArgumentException> {
            VectorEmbeddingRecord(id, fingerprint, "encoder-a", "v3", 2, floatArrayOf(Float.NaN, 0f))
        }
        assertFailsWith<IllegalArgumentException> {
            VectorEmbeddingRecord(id, fingerprint, "encoder-a", "v3", 2, floatArrayOf(Float.POSITIVE_INFINITY, 0f))
        }
        assertFailsWith<IllegalArgumentException> {
            VectorEmbeddingRecord(id, fingerprint, "encoder-a", "v3", 2, floatArrayOf(1f))
        }
    }

    @Test
    fun missingEmbedderUsesObservableLexicalOnlyFallback() {
        val exact = document(CognitiveId.generate(), lexical = "water source river")
        val partial = document(CognitiveId.generate(), lexical = "water quality")
        val report = retriever.retrieve(
            query = "water source",
            documents = listOf(partial, exact),
            embeddings = listOf(vector(exact), vector(partial)),
            encoderPolicy = policy,
            embedder = null
        )

        assertEquals(CognitiveRetrievalMode.DEGRADED_LEXICAL_ONLY, report.mode)
        assertEquals(RetrievalFallbackReason.NO_EMBEDDER, report.fallbackReason)
        assertEquals(exact.subjectId, report.hits.first().subjectId)
        assertTrue(report.hits.all { it.cosineSimilarity == null })
    }

    @Test
    fun emptyVectorIndexUsesObservableLexicalOnlyFallback() {
        val doc = document(CognitiveId.generate(), lexical = "geology mineral")
        val report = retriever.retrieve(
            "geology", listOf(doc), emptyList(), policy, embedder()
        )

        assertEquals(CognitiveRetrievalMode.DEGRADED_LEXICAL_ONLY, report.mode)
        assertEquals(RetrievalFallbackReason.NO_VECTOR_RECORDS, report.fallbackReason)
        assertEquals(0, report.compatibleVectorCount)
        assertEquals(1.0, report.hits.single().lexicalScore)
    }

    @Test
    fun lexicalAndConceptualScoresRemainSeparateAndOrderIsStable() {
        val concept = CognitiveId.generate()
        val both = document(CognitiveId.generate(), lexical = "soil agriculture", concepts = setOf(concept))
        val lexicalOnly = document(CognitiveId.generate(), lexical = "soil agriculture")
        val conceptualOnly = document(CognitiveId.generate(), lexical = "unrelated", concepts = setOf(concept))
        val report = retriever.retrieve(
            query = "soil agriculture",
            documents = listOf(conceptualOnly, lexicalOnly, both),
            embeddings = emptyList(),
            encoderPolicy = policy,
            embedder = null,
            queryConceptIds = setOf(concept)
        )

        val best = report.hits.first { it.subjectId == both.subjectId }
        assertEquals(1.0, best.lexicalScore)
        assertEquals(1.0, best.conceptualScore)
        assertEquals(1.0, report.hits.first { it.subjectId == lexicalOnly.subjectId }.lexicalScore)
        assertEquals(0.0, report.hits.first { it.subjectId == lexicalOnly.subjectId }.conceptualScore)
        assertEquals(1.0, report.hits.first { it.subjectId == conceptualOnly.subjectId }.conceptualScore)
        assertEquals(
            report.hits.map { it.subjectId.value },
            report.hits.map { it.subjectId.value }.sortedWith(
                compareByDescending<String> { value ->
                    report.hits.first { it.subjectId.value == value }.lexicalScore
                }.thenByDescending { value ->
                    report.hits.first { it.subjectId.value == value }.conceptualScore
                }.thenBy { it }
            )
        )
    }

    @Test
    fun duplicateAndOrphanedVectorRecordsAreExcludedWithDiagnostics() {
        val doc = document(CognitiveId.generate())
        val orphan = document(CognitiveId.generate())
        val report = retriever.retrieve(
            "query",
            listOf(doc),
            listOf(vector(doc), vector(doc), vector(orphan)),
            policy,
            embedder()
        )

        assertEquals(0, report.comparedVectorCount)
        assertEquals(2, report.excludedVectors.count {
            it.reason == VectorExclusionReason.DUPLICATE_SUBJECT_VECTOR
        })
        assertTrue(report.excludedVectors.any {
            it.subjectId == orphan.subjectId && it.reason == VectorExclusionReason.SUBJECT_NOT_IN_CURRENT_INDEX
        })
    }

    @Test
    fun invalidOrZeroQueryVectorFallsBackWithoutComparingIndexVectors() {
        val doc = document(CognitiveId.generate(), lexical = "local memory")
        val record = vector(doc)
        val invalid = retriever.retrieve("local", listOf(doc), listOf(record), policy, embedder(floatArrayOf(Float.NaN, 0f)))
        val zero = retriever.retrieve("local", listOf(doc), listOf(record), policy, embedder(floatArrayOf(0f, 0f)))

        assertEquals(RetrievalFallbackReason.INVALID_QUERY_VECTOR, invalid.fallbackReason)
        assertEquals(RetrievalFallbackReason.ZERO_NORM_QUERY_VECTOR, zero.fallbackReason)
        assertEquals(0, invalid.comparedVectorCount)
        assertEquals(0, zero.comparedVectorCount)
        assertTrue(invalid.hits.single().lexicalScore > 0.0)
    }

    @Test
    fun queryEmbedderFailureAndPolicyMismatchAreObservable() {
        val doc = document(CognitiveId.generate(), lexical = "memory retrieval")
        val failing = object : CognitiveQueryEmbedder {
            override val encoderId: String = policy.encoderId
            override val encoderVersion: String = policy.encoderVersion
            override val dimension: Int = policy.dimension
            override fun embed(query: String): FloatArray = error("synthetic embedder failure")
        }
        val mismatch = object : CognitiveQueryEmbedder {
            override val encoderId: String = "other-encoder"
            override val encoderVersion: String = policy.encoderVersion
            override val dimension: Int = policy.dimension
            override fun embed(query: String): FloatArray = floatArrayOf(1f, 0f)
        }

        val failedReport = retriever.retrieve("memory", listOf(doc), listOf(vector(doc)), policy, failing)
        val mismatchReport = retriever.retrieve("memory", listOf(doc), listOf(vector(doc)), policy, mismatch)

        assertEquals(RetrievalFallbackReason.EMBEDDER_FAILURE, failedReport.fallbackReason)
        assertEquals(RetrievalFallbackReason.EMBEDDER_POLICY_MISMATCH, mismatchReport.fallbackReason)
        assertEquals(CognitiveRetrievalMode.DEGRADED_LEXICAL_ONLY, failedReport.mode)
        assertEquals(CognitiveRetrievalMode.DEGRADED_LEXICAL_ONLY, mismatchReport.mode)
    }

    @Test
    fun zeroNormStoredVectorIsExcludedAndReported() {
        val doc = document(CognitiveId.generate())
        val zeroRecord = vector(doc, floatArrayOf(0f, 0f))
        val report = retriever.retrieve("query", listOf(doc), listOf(zeroRecord), policy, embedder())

        assertEquals(VectorExclusionReason.ZERO_NORM_VECTOR, report.excludedVectors.single().reason)
        assertEquals(RetrievalFallbackReason.NO_COMPATIBLE_VECTOR_RECORDS, report.fallbackReason)
        assertEquals(0, report.comparedVectorCount)
    }
}
