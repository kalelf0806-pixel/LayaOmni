package com.bennoura.laya.cognition

import java.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

public class CognitiveSerializationTest {
    private val now: Instant = Instant.parse("2026-12-11T00:00:00.123456789Z")

    @Test
    public fun typedCanonicalCodecsCoverEveryPersistableDomainRecord(): Unit {
        val objectTypes = setOf(
            CanonicalCognitiveCodecs.forSource().objectType,
            CanonicalCognitiveCodecs.forEvidence().objectType,
            CanonicalCognitiveCodecs.forClaim().objectType,
            CanonicalCognitiveCodecs.forInference().objectType,
            CanonicalCognitiveCodecs.forMemoryEpisode().objectType,
            CanonicalCognitiveCodecs.forConcept().objectType,
            CanonicalCognitiveCodecs.forRelation().objectType,
            CanonicalCognitiveCodecs.forRevision().objectType,
            CanonicalCognitiveCodecs.forCompetency().objectType,
            CanonicalCognitiveCodecs.forObjective().objectType,
            CanonicalCognitiveCodecs.forIntention().objectType,
            CanonicalCognitiveCodecs.forTemporalRecord().objectType
        )
        assertEquals(
            setOf(
                "cognitive-source",
                "cognitive-evidence",
                "cognitive-claim",
                "cognitive-inference",
                "memory-episode",
                "cognitive-concept",
                "cognitive-relation",
                "cognitive-revision",
                "cognitive-competency",
                "cognitive-objective",
                "cognitive-intention",
                "cognitive-temporal-record"
            ),
            objectTypes
        )

        val claim = CognitiveClaim(
            statement = "Version selector must be derived",
            domain = "serialization",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            schemaVersion = 2,
            recordedAt = now
        )
        assertFailsWith<UnsupportedSchemaVersionException> {
            CanonicalCognitiveCodecs.forClaim().encode(claim)
        }
    }

    @Test
    public fun cognitiveClaimRoundTripsWithNullsAndNanosecondPrecision(): Unit {
        val claim = CognitiveClaim(
            id = CognitiveId.parse("11111111-1111-4111-8111-111111111111"),
            statement = "Water boils at a pressure-dependent temperature",
            domain = "physics",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = now
        )
        val codec = CanonicalCognitiveCodec("cognitive-claim", CognitiveClaim.serializer()) { it.schemaVersion }
        val encoded = codec.encode(claim)
        assertEquals(claim, codec.decode(encoded.json))
        assertTrue(encoded.json.contains("\"scope\":null"))
        assertTrue(encoded.json.contains("\"validUntil\":null"))
        assertEquals(64, encoded.sha256.length)
        assertEquals(encoded.sha256, codec.encode(claim).sha256)
        assertEquals(encoded.json, codec.encode(claim).json)

        val filled = claim.copy(
            evidence = listOf(
                ClaimEvidenceLink(
                    CognitiveId.parse("77777777-7777-4777-8777-777777777777"),
                    EvidenceRelation.SUPPORTS,
                    "Replicated in a controlled test"
                )
            ),
            conceptIds = listOf(CognitiveId.parse("88888888-8888-4888-8888-888888888888")),
            scope = "At standard atmospheric pressure",
            exceptions = listOf("Different pressure changes the boiling point"),
            revision = 2,
            validFrom = now,
            validUntil = now.plusSeconds(60)
        )
        assertEquals(filled, codec.decode(codec.encode(filled).json))
    }

    @Test
    public fun unversionedSourceUsesTheCanonicalCodecWithoutSyntheticVersionSelector(): Unit {
        val source = CognitiveSource(
            kind = CognitiveSourceKind.DOCUMENT,
            locator = "synthetic://source/no-schema-version"
        )
        assertRoundTrip("cognitive-source", CognitiveSource.serializer(), source)
    }

    @Test
    public fun sourceAndEvidenceRoundTripPreserveUuidInstantAndDouble(): Unit {
        val source = CognitiveSource(
            id = CognitiveId.parse("22222222-2222-4222-8222-222222222222"),
            kind = CognitiveSourceKind.INSTRUMENT,
            locator = "sensor://thermometer/42",
            publishedAt = now,
            acquiredAt = now.plusNanos(7)
        )
        val sourceCodec = CanonicalCognitiveCodecs.forSource()
        assertEquals(source, sourceCodec.decode(sourceCodec.encode(source).json))

        val unknownSource = source.copy(
            id = CognitiveId.parse("44444444-4444-4444-8444-444444444444"),
            kind = CognitiveSourceKind.UNKNOWN,
            locator = "legacy://unknown/source"
        )
        val unknownSourceCodec = CanonicalCognitiveCodecs.forSource()
        val unknownSourceEncoded = unknownSourceCodec.encode(unknownSource)
        assertEquals(unknownSource, unknownSourceCodec.decode(unknownSourceEncoded.json))

        val evidence = CognitiveEvidence(
            id = CognitiveId.parse("33333333-3333-4333-8333-333333333333"),
            sourceId = source.id,
            kind = EvidenceKind.MEASUREMENT,
            locator = "sample/1",
            measuredValue = 20.125,
            unit = "°C",
            uncertainty = 0.015625,
            observedAt = now.plusNanos(123)
        )
        val evidenceCodec = CanonicalCognitiveCodecs.forEvidence()
        val encoded = evidenceCodec.encode(evidence)
        assertEquals(evidence, evidenceCodec.decode(encoded.json))
        assertTrue(encoded.json.contains("\"id\":\"33333333-3333-4333-8333-333333333333\""))
        assertTrue(!encoded.json.contains("\"id\":{"))
    }

    @Test
    public fun rejectsTruncatedJsonAndFutureSchemaVersions(): Unit {
        val claim = CognitiveClaim(
            statement = "A test proposition",
            domain = "test",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = now
        )
        val codec = CanonicalCognitiveCodec("cognitive-claim", CognitiveClaim.serializer()) { it.schemaVersion }
        val encoded = codec.encode(claim)
        assertFailsWith<SerializationException> { codec.decode(encoded.json.dropLast(3)) }
        val future = encoded.json.replace("\"schemaVersion\":1", "\"schemaVersion\":2")
        assertFailsWith<UnsupportedSchemaVersionException> { codec.decode(future) }
        val invalid = encoded.json.replace("\"schemaVersion\":1", "\"schemaVersion\":0")
        assertFailsWith<UnsupportedSchemaVersionException> { codec.decode(invalid) }
    }

    @Test
    public fun rejectsWrongJsonPrimitiveTypesInCanonicalEnvelope(): Unit {
        val claim = CognitiveClaim(
            statement = "Envelope primitive validation",
            domain = "test",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = now
        )
        val encoded = CanonicalCognitiveCodecs.forClaim().encode(claim).json

        val malformedEnvelopes = listOf(
            encoded.replaceFirst("\"formatVersion\":1", "\"formatVersion\":\"1\""),
            encoded.replaceFirst("\"objectType\":\"cognitive-claim\"", "\"objectType\":42"),
            encoded.replace(
                "\"schemaVersion\":1,\"sha256\"",
                "\"schemaVersion\":\"1\",\"sha256\""
            ),
            encoded.substringBefore("\"sha256\":") + "\"sha256\":true}"
        )
        malformedEnvelopes.forEach { malformed ->
            assertFailsWith<SerializationException> {
                CanonicalCognitiveCodecs.forClaim().decode(malformed)
            }
        }

        val invalidPayloadVersion = encoded.replaceFirst(
            "\"schemaVersion\":1",
            "\"schemaVersion\":\"1\""
        )
        assertFailsWith<SerializationException> {
            CanonicalCognitiveCodecs.forClaim().decode(invalidPayloadVersion)
        }
    }

    @Test
    public fun defaultCodecDerivesSchemaVersionFromVersionedPayload(): Unit {
        val claim = CognitiveClaim(
            statement = "Schema version inference",
            domain = "test",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = now
        )
        val codec = CanonicalCognitiveCodec("cognitive-claim", CognitiveClaim.serializer())
        val encoded = codec.encode(claim)
        assertEquals(claim, codec.decode(encoded.json))

        val unsupportedClaim = claim.copy(schemaVersion = 2)
        assertFailsWith<UnsupportedSchemaVersionException> {
            codec.encode(unsupportedClaim)
        }
    }

    @Test
    public fun rejectsUnknownPayloadFieldsAndViolatedDomainInvariants(): Unit {
        val unknownPayload = """
            {
              "id":"44444444-4444-4444-8444-444444444444",
              "statement":"Unknown field test",
              "domain":"test",
              "status":"HYPOTHESIS",
              "evidence":[],
              "conceptIds":[],
              "scope":null,
              "exceptions":[],
              "schemaVersion":1,
              "revision":1,
              "recordedAt":"2026-12-11T00:00:00Z",
              "validFrom":null,
              "validUntil":null,
              "futureField":"must-not-be-ignored"
            }
        """.trimIndent()
        assertFailsWith<SerializationException> {
            CanonicalJson.instance.decodeFromString(CognitiveClaim.serializer(), unknownPayload)
        }

        val invalidValidity = unknownPayload
            .replace("\"futureField\":\"must-not-be-ignored\",", "")
            .replace("\"validFrom\":null", "\"validFrom\":\"2026-12-12T00:00:00Z\"")
            .replace("\"validUntil\":null", "\"validUntil\":\"2026-12-11T00:00:00Z\"")
        assertFailsWith<IllegalArgumentException> {
            CanonicalJson.instance.decodeFromString(CognitiveClaim.serializer(), invalidValidity)
        }

        val invalidMeasurement = """
            {
              "id":"55555555-5555-4555-8555-555555555555",
              "sourceId":"66666666-6666-4666-8666-666666666666",
              "kind":"MEASUREMENT",
              "locator":"sample/2",
              "content":null,
              "measuredValue":12.0,
              "unit":"m",
              "uncertainty":-0.1,
              "observedAt":null
            }
        """.trimIndent()
        assertFailsWith<IllegalArgumentException> {
            CanonicalJson.instance.decodeFromString(CognitiveEvidence.serializer(), invalidMeasurement)
        }
        assertFailsWith<SerializationException> {
            CanonicalJson.instance.decodeFromString(
                CognitiveEvidence.serializer(),
                invalidMeasurement.replace("\"measuredValue\":12.0", "\"measuredValue\":NaN")
            )
        }

        val corroboratedWithoutSupport = unknownPayload
            .replace("\"futureField\":\"must-not-be-ignored\",", "")
            .replace("\"status\":\"HYPOTHESIS\"", "\"status\":\"CORROBORATED\"")
        assertFailsWith<IllegalArgumentException> {
            CanonicalJson.instance.decodeFromString(CognitiveClaim.serializer(), corroboratedWithoutSupport)
        }
    }

    @Test
    public fun everyCognitiveValueTypeRoundTripsThroughCanonicalEnvelope(): Unit {
        val source = CognitiveSource(
            kind = CognitiveSourceKind.DOCUMENT,
            locator = "https://example.test/source",
            title = "Primary document",
            version = "edition-2",
            fingerprint = "sha256:source",
            authorOrPublisher = "Publisher",
            publishedAt = now.minusSeconds(30),
            acquiredAt = now,
            accessedAt = now.plusSeconds(1),
            rights = "Open access"
        )
        val evidence = CognitiveEvidence(
            sourceId = source.id,
            kind = EvidenceKind.OBSERVATION,
            locator = "page/1",
            content = "Observed value",
            measuredValue = 12.5,
            unit = "°C",
            uncertainty = 0.1,
            observedAt = now
        )
        val claim = CognitiveClaim(
            statement = "Observed proposition",
            domain = "test-domain",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = listOf(ClaimEvidenceLink(evidence.id, EvidenceRelation.SUPPORTS)),
            recordedAt = now
        )
        val inference = CognitiveInference(
            conclusionClaimId = claim.id,
            premiseClaimIds = listOf(CognitiveId.generate()),
            premiseEvidenceIds = listOf(evidence.id),
            method = InferenceMethod.DEDUCTION,
            algorithmOrModel = "symbolic-engine",
            algorithmOrModelVersion = "1.2",
            assumptions = listOf("Closed system"),
            parameters = mapOf("precision" to "high"),
            limitations = listOf("Finite input domain"),
            resultSummary = "Derived result",
            uncertainty = 0.02,
            cost = InferenceCost(elapsedMillis = 12, energyJoules = 0.125),
            status = InferenceValidationStatus.REVIEWED,
            createdAt = now
        )
        val cost = InferenceCost(elapsedMillis = 12, energyJoules = 0.125)
        val action = EpisodeAction("Inspect sample", "Completed")
        val consequence = EpisodeConsequence("Sample recorded", evidence.id)
        val calibration = CalibrationReference("instrument-1", "calibration-1", now, now.plusSeconds(60))
        val episode = MemoryEpisode(
            kind = "measurement",
            actorId = "sensor-1",
            context = "Laboratory",
            objective = "Characterize sample",
            occurredAt = now,
            acquiredAt = now.plusNanos(1),
            recordedAt = now.plusNanos(2),
            evidenceIds = listOf(evidence.id),
            actions = listOf(action),
            consequences = listOf(consequence),
            calibration = listOf(calibration)
        )
        val concept = CognitiveConcept(
            labels = mapOf("en" to "Water"),
            definitions = mapOf("en" to "A chemical substance"),
            externalUris = mapOf("wikidata" to "https://www.wikidata.org/entity/Q283")
        )
        val provenance = RelationProvenance(source.id, evidence.id, "Source-backed", now)
        val relation = CognitiveRelation(
            fromId = source.id,
            toId = evidence.id,
            predicate = CognitiveRelationPredicate.SUPPORTS,
            provenance = provenance,
            validFrom = now,
            validUntil = now.plusSeconds(60)
        )
        val revision = CognitiveRevision(
            subjectId = claim.id,
            revisionNumber = 2,
            predecessorRevisionId = CognitiveId.generate(),
            changeKind = RevisionChangeKind.UPDATED,
            reason = "Corrected measurement",
            contentFingerprint = "sha256:revision",
            createdAt = now
        )
        val validationTest = CompetencyValidationTest(
            name = "basic-check",
            description = "Checks the procedure",
            expectedResult = "Pass",
            outcome = CompetencyTestOutcome.PASSED,
            lastRunAt = now,
            evidenceIds = listOf(evidence.id)
        )
        val competency = CognitiveCompetency(
            name = "Measure temperature",
            domain = "physics",
            description = "A temperature measurement method",
            method = "Use a calibrated sensor",
            preconditions = listOf("Sensor available"),
            requiredResources = listOf("Thermometer"),
            risks = listOf("Calibration drift"),
            validationTests = listOf(validationTest),
            approvalStatus = CompetencyApprovalStatus.UNDER_REVIEW,
            createdAt = now,
            reviewedAt = now
        )
        val criterion = ObjectiveCriterion("accuracy", "Meet the stated tolerance", isMandatory = false)
        val objective = CognitiveObjective(
            statement = "Measure the sample",
            domain = "physics",
            successCriteria = listOf(criterion),
            status = ObjectiveStatus.ACTIVE,
            createdAt = now,
            reviewedAt = now
        )
        val intention = CognitiveIntention(
            objectiveId = objective.id,
            intendedAction = "Repeat the measurement",
            context = "After sensor stabilization",
            status = IntentionStatus.ACTIVE,
            createdAt = now,
            reviewedAt = now
        )
        val temporal = CognitiveTemporalRecord(
            subjectId = claim.id,
            occurredAt = now.minusSeconds(3),
            sourcePublishedAt = now.minusSeconds(2),
            sourceModifiedAt = now.minusSeconds(1),
            acquiredAt = now,
            recordedAt = now.plusSeconds(1),
            lastVerifiedAt = now,
            validFrom = now.minusSeconds(10),
            validUntil = now.plusSeconds(120),
            supersededAt = now.plusSeconds(120)
        )
        val freshness = FreshnessAssessment(
            subjectId = claim.id,
            status = InformationFreshness.NOT_YET_VERIFIED,
            assessedAt = now,
            basisAt = now.minusSeconds(5),
            explanation = "Verification evidence is pending",
            futureTimestampFields = listOf("sourceModifiedAt")
        )
        val authority = SourceAuthorityAssessment(
            sourceId = source.id,
            domain = claim.domain,
            role = SourceAuthorityRole.PRIMARY,
            independenceGroupId = "group-a",
            rationale = "Direct source",
            assessedAt = now,
            assessmentMethod = "Manual review"
        )
        val candidate = ClaimComparisonCandidate(claim, ClaimPosition.AFFIRMS)
        val evaluation = ClaimEvidenceEvaluation(
            claimId = claim.id,
            supportingEvidenceCount = 1,
            contradictingEvidenceCount = 0,
            independentSupportingSourceGroups = setOf("group-a"),
            independentContradictingSourceGroups = emptySet(),
            applicableSourceAuthority = listOf(authority),
            unassessedSourceIds = emptySet(),
            missingEvidenceIds = emptySet(),
            missingSourceIds = emptySet(),
            freshness = freshness
        )
        val opposing = OpposingClaimPair(claim.id, CognitiveId.generate())
        val comparison = ClaimComparisonReport(
            comparisonKey = "same-proposition",
            assessedAt = now,
            candidates = listOf(evaluation),
            opposingPairs = listOf(opposing),
            notes = listOf("Review required")
        )
        val measurement = MeasurementEvidenceProfile(evidence.id, 12.5, 0.1, "°C")
        val profile = CognitiveKnowledgeRankingProfile(
            claimId = claim.id,
            epistemicStatus = claim.status,
            supportingEvidenceKinds = mapOf(EvidenceKind.OBSERVATION to 1),
            contradictingEvidenceKinds = emptyMap(),
            measurementEvidence = listOf(measurement),
            sourceAuthorityRoles = setOf(SourceAuthorityRole.PRIMARY),
            sourceAuthorityAssessments = listOf(authority),
            independentSupportingSourceGroupCount = 1,
            independentContradictingSourceGroupCount = 0,
            unresolvedEvidenceIds = emptySet(),
            unresolvedSourceIds = emptySet(),
            unassessedSourceIds = emptySet(),
            freshness = InformationFreshness.NOT_YET_VERIFIED,
            revision = 1,
            recordedAt = now,
            validFrom = now.minusSeconds(10),
            validUntil = now.plusSeconds(120)
        )
        val secondClaimId = CognitiveId.generate()
        val secondProfile = profile.copy(claimId = secondClaimId)
        val dimensions = KnowledgeRankingDimension.entries.map {
            RankingDimensionAssessment(it, RankingDimensionRelation.EQUIVALENT, "Equivalent")
        }
        val pairwise = PairwiseKnowledgeRanking(
            claim.id,
            secondClaimId,
            PairwiseKnowledgeRankingOutcome.EQUIVALENT,
            dimensions
        )
        val rankingReport = CognitiveKnowledgeRankingReport(
            comparisonKey = "same-proposition",
            assessedAt = now,
            profiles = listOf(profile, secondProfile),
            pairwiseComparisons = listOf(pairwise),
            nonDominatedClaimIds = listOf(claim.id, secondClaimId),
            notes = listOf("Partial-order report")
        )

        assertRoundTrip("cognitive-id", CognitiveId.serializer(), source.id)
        assertRoundTrip("cognitive-source", CognitiveSource.serializer(), source)
        assertRoundTrip("cognitive-evidence", CognitiveEvidence.serializer(), evidence)
        assertRoundTrip("claim-evidence-link", ClaimEvidenceLink.serializer(), claim.evidence.single())
        assertRoundTrip("cognitive-claim", CognitiveClaim.serializer(), claim) { it.schemaVersion }
        assertRoundTrip("inference-cost", InferenceCost.serializer(), cost)
        assertRoundTrip("cognitive-inference", CognitiveInference.serializer(), inference) { it.schemaVersion }
        assertRoundTrip("episode-action", EpisodeAction.serializer(), action)
        assertRoundTrip("episode-consequence", EpisodeConsequence.serializer(), consequence)
        assertRoundTrip("calibration-reference", CalibrationReference.serializer(), calibration)
        assertRoundTrip("memory-episode", MemoryEpisode.serializer(), episode) { it.schemaVersion }
        assertRoundTrip("cognitive-concept", CognitiveConcept.serializer(), concept) { it.schemaVersion }
        assertRoundTrip("relation-provenance", RelationProvenance.serializer(), provenance)
        assertRoundTrip("cognitive-relation", CognitiveRelation.serializer(), relation) { it.schemaVersion }
        assertRoundTrip("cognitive-revision", CognitiveRevision.serializer(), revision) { it.schemaVersion }
        assertRoundTrip("competency-validation-test", CompetencyValidationTest.serializer(), validationTest)
        assertRoundTrip("cognitive-competency", CognitiveCompetency.serializer(), competency) { it.schemaVersion }
        assertRoundTrip("objective-criterion", ObjectiveCriterion.serializer(), criterion)
        assertRoundTrip("cognitive-objective", CognitiveObjective.serializer(), objective) { it.schemaVersion }
        assertRoundTrip("cognitive-intention", CognitiveIntention.serializer(), intention) { it.schemaVersion }
        assertRoundTrip("cognitive-temporal-record", CognitiveTemporalRecord.serializer(), temporal) { it.schemaVersion }
        assertRoundTrip("freshness-assessment", FreshnessAssessment.serializer(), freshness)
        assertRoundTrip("source-authority-assessment", SourceAuthorityAssessment.serializer(), authority)
        assertRoundTrip("claim-comparison-candidate", ClaimComparisonCandidate.serializer(), candidate)
        assertRoundTrip("claim-evidence-evaluation", ClaimEvidenceEvaluation.serializer(), evaluation)
        assertRoundTrip("opposing-claim-pair", OpposingClaimPair.serializer(), opposing)
        assertRoundTrip("claim-comparison-report", ClaimComparisonReport.serializer(), comparison)
        assertRoundTrip("measurement-evidence-profile", MeasurementEvidenceProfile.serializer(), measurement)
        assertRoundTrip("knowledge-ranking-profile", CognitiveKnowledgeRankingProfile.serializer(), profile)
        assertRoundTrip("ranking-dimension-assessment", RankingDimensionAssessment.serializer(), dimensions.first())
        assertRoundTrip("pairwise-knowledge-ranking", PairwiseKnowledgeRanking.serializer(), pairwise)
        assertRoundTrip("knowledge-ranking-report", CognitiveKnowledgeRankingReport.serializer(), rankingReport)
    }

    private fun <T> assertRoundTrip(
        type: String,
        serializer: KSerializer<T>,
        value: T,
        schemaVersion: ((T) -> Int)? = null
    ): Unit {
        val codec = CanonicalCognitiveCodec(type, serializer, schemaVersion)
        val encoded = codec.encode(value)
        assertEquals(value, codec.decode(encoded.json), "Round-trip failed for $type")
        assertEquals(encoded.json, codec.encode(value).json, "Encoding is not deterministic for $type")
        assertEquals(encoded.sha256, codec.encode(value).sha256, "Fingerprint is not deterministic for $type")
    }

    @Test
    public fun canonicalizesUnorderedMapsAndSetsAndRejectsTampering(): Unit {
        val conceptFirst = CognitiveConcept(
            labels = linkedMapOf("en" to "Water", "fr" to "Eau")
        )
        val conceptSecond = conceptFirst.copy(
            labels = linkedMapOf("fr" to "Eau", "en" to "Water")
        )
        val conceptCodec = CanonicalCognitiveCodec("cognitive-concept", CognitiveConcept.serializer()) {
            it.schemaVersion
        }
        assertEquals(conceptCodec.encode(conceptFirst).json, conceptCodec.encode(conceptSecond).json)

        val id = CognitiveId.generate()
        val evaluationFirst = ClaimEvidenceEvaluation(
            claimId = id,
            supportingEvidenceCount = 0,
            contradictingEvidenceCount = 0,
            independentSupportingSourceGroups = linkedSetOf("z-group", "a-group"),
            independentContradictingSourceGroups = emptySet(),
            applicableSourceAuthority = emptyList(),
            unassessedSourceIds = emptySet(),
            missingEvidenceIds = linkedSetOf(CognitiveId.generate(), CognitiveId.generate()),
            missingSourceIds = emptySet(),
            freshness = null
        )
        val evaluationSecond = evaluationFirst.copy(
            independentSupportingSourceGroups = linkedSetOf("a-group", "z-group"),
            missingEvidenceIds = evaluationFirst.missingEvidenceIds.reversed().toSet()
        )
        val evaluationCodec = CanonicalCognitiveCodec(
            "claim-evidence-evaluation",
            ClaimEvidenceEvaluation.serializer()
        )
        assertEquals(evaluationCodec.encode(evaluationFirst).json, evaluationCodec.encode(evaluationSecond).json)

        val claim = CognitiveClaim(
            statement = "Integrity test",
            domain = "test",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = now
        )
        val claimCodec = CanonicalCognitiveCodec("cognitive-claim", CognitiveClaim.serializer()) {
            it.schemaVersion
        }
        val encoded = claimCodec.encode(claim)
        val changedDigest = encoded.json.replace(encoded.sha256, "0".repeat(64))
        assertFailsWith<SerializationException> { claimCodec.decode(changedDigest) }
        val unknownEnvelopeField = encoded.json.replaceFirst("{", "{\"unexpected\":1,")
        assertFailsWith<SerializationException> { claimCodec.decode(unknownEnvelopeField) }
    }

    @Test
    public fun rejectsNonCanonicalInstantsAndNonFiniteFloatingPointValues(): Unit {
        val nonCanonicalInstant = """
            {
              "id":"99999999-9999-4999-8999-999999999999",
              "kind":"DOCUMENT",
              "locator":"source://test",
              "title":null,
              "version":null,
              "fingerprint":null,
              "authorOrPublisher":null,
              "publishedAt":"2026-12-11T00:00:00.123456789+00:00",
              "acquiredAt":null,
              "accessedAt":null,
              "rights":null
            }
        """.trimIndent()
        assertFailsWith<SerializationException> {
            CanonicalJson.instance.decodeFromString(CognitiveSource.serializer(), nonCanonicalInstant)
        }

        val nonFiniteCostValues = listOf("NaN", "Infinity", "-Infinity")
        nonFiniteCostValues.forEach { raw ->
            val json = """{"elapsedMillis":12,"energyJoules":$raw}"""
            assertFailsWith<SerializationException> {
                CanonicalJson.instance.decodeFromString(InferenceCost.serializer(), json)
            }
        }

        val nonFiniteEvidence = """
            {
              "id":"aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
              "sourceId":"bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
              "kind":"MEASUREMENT",
              "locator":"sample/3",
              "content":null,
              "measuredValue":12.0,
              "unit":"m",
              "uncertainty":NaN,
              "observedAt":null
            }
        """.trimIndent()
        assertFailsWith<SerializationException> {
            CanonicalJson.instance.decodeFromString(CognitiveEvidence.serializer(), nonFiniteEvidence)
        }
    }

    @Test
    public fun fingerprintChangesWhenPayloadChanges(): Unit {
        val first = CognitiveClaim(
            statement = "A",
            domain = "test",
            status = EpistemicStatus.HYPOTHESIS,
            evidence = emptyList(),
            recordedAt = now
        )
        val second = first.copy(statement = "B")
        val codec = CanonicalCognitiveCodec("cognitive-claim", CognitiveClaim.serializer()) { it.schemaVersion }
        assertNotEquals(codec.encode(first).sha256, codec.encode(second).sha256)
    }
}
