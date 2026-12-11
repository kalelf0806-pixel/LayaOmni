package com.bennoura.laya.cognition

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Canonical string representation of a CognitiveId (bare UUID, never a nested object). */
public object CognitiveIdSerializer : KSerializer<CognitiveId> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("CognitiveId", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: CognitiveId): Unit {
        encoder.encodeString(value.value)
    }

    override fun deserialize(decoder: Decoder): CognitiveId {
        val raw = decoder.decodeString()
        val parsed = try {
            CognitiveId.parse(raw)
        } catch (failure: RuntimeException) {
            throw SerializationException("Invalid canonical CognitiveId UUID: $raw", failure)
        }
        if (parsed.value != raw) {
            throw SerializationException("CognitiveId must use lowercase canonical UUID form")
        }
        return parsed
    }
}

/** ISO-8601 UTC Instant representation retaining the full nanosecond precision. */
public object InstantIso8601Serializer : KSerializer<Instant> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("InstantIso8601", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Instant): Unit {
        encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): Instant {
        val raw = decoder.decodeString()
        val parsed = try {
            Instant.parse(raw)
        } catch (failure: RuntimeException) {
            throw SerializationException("Invalid ISO-8601 UTC instant: $raw", failure)
        }
        if (parsed.toString() != raw) {
            throw SerializationException("Instant must use canonical Instant.toString() form")
        }
        return parsed
    }
}

/** Raised rather than silently interpreting data written with an unsupported schema. */
public class UnsupportedSchemaVersionException(
    public val objectType: String,
    public val unsupportedVersion: Int
) : IllegalArgumentException(
    "Unsupported schema version $unsupportedVersion for $objectType; supported version is 1"
)

/**
 * Canonical, integrity-checked envelope for one cognitive-domain value.
 *
 * The domain classes remain independent of Android and storage. Their generated
 * serializers are selected by the caller and this codec owns the persistence format.
 */
public class CanonicalCognitiveCodec<T>(
    public val objectType: String,
    private val serializer: KSerializer<T>,
    private val schemaVersionOf: ((T) -> Int)? = null
) {
    init {
        require(objectType.isNotBlank()) { "Object type must not be blank" }
    }

    public fun encode(value: T): CanonicalEncodedRecord {
        val payload = canonicalize(CanonicalJson.instance.encodeToJsonElement(serializer, value))
        val payloadVersion = readPayloadSchemaVersion(payload)
        val schemaVersion = schemaVersionOf?.invoke(value) ?: payloadVersion ?: 1
        validateSchemaVersion(schemaVersion)
        if (payloadVersion != null && payloadVersion != schemaVersion) {
            throw IllegalArgumentException("Envelope and payload schema versions differ")
        }
        val unsignedEnvelope = canonicalize(buildJsonObject {
            put("formatVersion", JsonPrimitive(FORMAT_VERSION))
            put("objectType", JsonPrimitive(objectType))
            put("schemaVersion", JsonPrimitive(schemaVersion))
            put("payload", payload)
        })
        val fingerprint = sha256(unsignedEnvelope.toString())
        val completeEnvelope = canonicalize(buildJsonObject {
            unsignedEnvelope.jsonObject.forEach { (key, element) -> put(key, element) }
            put("sha256", JsonPrimitive(fingerprint))
        })
        return CanonicalEncodedRecord(completeEnvelope.toString(), fingerprint)
    }

    public fun decode(encoded: String): T {
        val envelope = try {
            CanonicalJson.instance.parseToJsonElement(encoded).jsonObject
        } catch (failure: RuntimeException) {
            throw SerializationException("Invalid canonical cognitive JSON envelope", failure)
        }
        val expectedKeys = setOf("formatVersion", "objectType", "schemaVersion", "payload", "sha256")
        if (envelope.keys != expectedKeys) {
            throw SerializationException("Canonical envelope fields do not match the required schema")
        }
        val formatVersion = requiredJsonInteger(envelope, "formatVersion")
        if (formatVersion != FORMAT_VERSION) {
            throw UnsupportedSchemaVersionException("canonical-envelope", formatVersion)
        }
        val actualType = requiredJsonString(envelope, "objectType")
        if (actualType != objectType) {
            throw SerializationException("Expected $objectType but received $actualType")
        }
        val schemaVersion = requiredJsonInteger(envelope, "schemaVersion")
        validateSchemaVersion(schemaVersion)

        val payload = canonicalize(envelope.getValue("payload"))
        val payloadVersion = readPayloadSchemaVersion(payload)
        if (payloadVersion != null && payloadVersion != schemaVersion) {
            throw SerializationException("Envelope and payload schema versions differ")
        }
        val unsignedEnvelope = canonicalize(buildJsonObject {
            put("formatVersion", JsonPrimitive(formatVersion))
            put("objectType", JsonPrimitive(actualType))
            put("schemaVersion", JsonPrimitive(schemaVersion))
            put("payload", payload)
        })
        val expectedFingerprint = sha256(unsignedEnvelope.toString())
        val suppliedFingerprint = requiredJsonString(envelope, "sha256")
        if (!constantTimeEquals(expectedFingerprint, suppliedFingerprint)) {
            throw SerializationException("Canonical record SHA-256 integrity check failed")
        }
        return CanonicalJson.instance.decodeFromJsonElement(serializer, payload)
    }

    private fun requiredJsonString(envelope: JsonObject, key: String): String {
        val element = envelope[key]
        if (element !is JsonPrimitive || !element.isString) {
            throw SerializationException("$key must be a JSON string")
        }
        return element.content
    }

    private fun requiredJsonInteger(envelope: JsonObject, key: String): Int {
        val element = envelope[key]
        if (element !is JsonPrimitive || element.isString || element.intOrNull == null) {
            throw SerializationException("$key must be a JSON integer")
        }
        return requireNotNull(element.intOrNull)
    }

    private fun readPayloadSchemaVersion(payload: JsonElement): Int? {
        val objectPayload = payload as? JsonObject ?: return null
        if ("schemaVersion" !in objectPayload) return null
        val element = objectPayload.getValue("schemaVersion")
        if (element !is JsonPrimitive || element.isString || element.intOrNull == null) {
            throw SerializationException("payload.schemaVersion must be a JSON integer")
        }
        return requireNotNull(element.intOrNull)
    }

    private fun validateSchemaVersion(version: Int) {
        if (version != SUPPORTED_SCHEMA_VERSION) {
            throw UnsupportedSchemaVersionException(objectType, version)
        }
    }

    private fun sha256(value: String): String =
        HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(StandardCharsets.UTF_8))
        )

    private fun constantTimeEquals(first: String, second: String): Boolean =
        MessageDigest.isEqual(
            first.toByteArray(StandardCharsets.US_ASCII),
            second.toByteArray(StandardCharsets.US_ASCII)
        )

    private fun canonicalize(element: JsonElement, propertyName: String? = null): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.entries.sortedBy { it.key }.associate { (key, value) ->
                key to canonicalize(value, key)
            }
        )
        is JsonArray -> {
            val values = element.map { canonicalize(it) }
            if (propertyName != null && propertyName in UNORDERED_SET_PROPERTIES) {
                JsonArray(values.sortedBy { it.toString() })
            } else {
                JsonArray(values)
            }
        }
        else -> element
    }

    private companion object {
        const val FORMAT_VERSION: Int = 1
        const val SUPPORTED_SCHEMA_VERSION: Int = 1
        val UNORDERED_SET_PROPERTIES: Set<String> = setOf(
            "sourceAuthorityRoles",
            "unresolvedEvidenceIds",
            "unresolvedSourceIds",
            "unassessedSourceIds",
            "missingEvidenceIds",
            "missingSourceIds",
            "independentSupportingSourceGroups",
            "independentContradictingSourceGroups"
        )
    }
}

/**
 * Typed factories for every persistable top-level cognitive record with a stable CognitiveId.
 * Supporting value objects are serialized as part of their owning records rather than stored
 * as independent canonical records.
 *
 * Every record that declares schemaVersion passes its own property to the codec. Source and
 * evidence records intentionally have no schemaVersion field. The generic codec can still
 * derive a version from a serialized payload when a caller does not provide a selector.
 */
public object CanonicalCognitiveCodecs {
    public fun forSource(): CanonicalCognitiveCodec<CognitiveSource> =
        CanonicalCognitiveCodec("cognitive-source", CognitiveSource.serializer())

    public fun forEvidence(): CanonicalCognitiveCodec<CognitiveEvidence> =
        CanonicalCognitiveCodec("cognitive-evidence", CognitiveEvidence.serializer())

    public fun forClaim(): CanonicalCognitiveCodec<CognitiveClaim> =
        CanonicalCognitiveCodec("cognitive-claim", CognitiveClaim.serializer()) { it.schemaVersion }

    public fun forInference(): CanonicalCognitiveCodec<CognitiveInference> =
        CanonicalCognitiveCodec("cognitive-inference", CognitiveInference.serializer()) { it.schemaVersion }

    public fun forMemoryEpisode(): CanonicalCognitiveCodec<MemoryEpisode> =
        CanonicalCognitiveCodec("memory-episode", MemoryEpisode.serializer()) { it.schemaVersion }

    public fun forConcept(): CanonicalCognitiveCodec<CognitiveConcept> =
        CanonicalCognitiveCodec("cognitive-concept", CognitiveConcept.serializer()) { it.schemaVersion }

    public fun forRelation(): CanonicalCognitiveCodec<CognitiveRelation> =
        CanonicalCognitiveCodec("cognitive-relation", CognitiveRelation.serializer()) { it.schemaVersion }

    public fun forRevision(): CanonicalCognitiveCodec<CognitiveRevision> =
        CanonicalCognitiveCodec("cognitive-revision", CognitiveRevision.serializer()) { it.schemaVersion }

    public fun forCompetency(): CanonicalCognitiveCodec<CognitiveCompetency> =
        CanonicalCognitiveCodec("cognitive-competency", CognitiveCompetency.serializer()) { it.schemaVersion }

    public fun forObjective(): CanonicalCognitiveCodec<CognitiveObjective> =
        CanonicalCognitiveCodec("cognitive-objective", CognitiveObjective.serializer()) { it.schemaVersion }

    public fun forIntention(): CanonicalCognitiveCodec<CognitiveIntention> =
        CanonicalCognitiveCodec("cognitive-intention", CognitiveIntention.serializer()) { it.schemaVersion }

    public fun forTemporalRecord(): CanonicalCognitiveCodec<CognitiveTemporalRecord> =
        CanonicalCognitiveCodec("cognitive-temporal-record", CognitiveTemporalRecord.serializer()) { it.schemaVersion }
}

/** Exact canonical JSON and its SHA-256 content fingerprint. */
public data class CanonicalEncodedRecord(
    public val json: String,
    public val sha256: String
) {
    init {
        require(sha256.matches(Regex("[0-9a-f]{64}"))) {
            "SHA-256 fingerprint must be 64 lowercase hexadecimal characters"
        }
    }
}

/** Shared strict JSON configuration; defaults and nulls are always emitted. */
public object CanonicalJson {
    public val instance: Json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = false
        isLenient = false
        allowSpecialFloatingPointValues = false
        coerceInputValues = false
        prettyPrint = false
    }
}
