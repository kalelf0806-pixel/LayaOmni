package com.bennoura.laya.cognition

import java.time.Instant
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
    public fun sourceAndEvidenceRoundTripPreserveUuidInstantAndDouble(): Unit {
        val source = CognitiveSource(
            id = CognitiveId.parse("22222222-2222-4222-8222-222222222222"),
            kind = CognitiveSourceKind.INSTRUMENT,
            locator = "sensor://thermometer/42",
            publishedAt = now,
            acquiredAt = now.plusNanos(7)
        )
        val sourceCodec = CanonicalCognitiveCodec("cognitive-source", CognitiveSource.serializer())
        assertEquals(source, sourceCodec.decode(sourceCodec.encode(source).json))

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
        val evidenceCodec = CanonicalCognitiveCodec("cognitive-evidence", CognitiveEvidence.serializer())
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
