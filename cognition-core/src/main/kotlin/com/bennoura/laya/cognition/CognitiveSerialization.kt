package com.bennoura.laya.cognition

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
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
    private val schemaVersionOf: (T) -> Int = { 1 }
) {
    init {
        require(objectType.isNotBlank()) { "Object type must not be blank" }
    }

    public fun encode(value: T): CanonicalEncodedRecord {
        val schemaVersion = schemaVersionOf(value)
        validateSchemaVersion(schemaVersion)
        val payload = canonicalize(CanonicalJson.instance.encodeToJsonElement(serializer, value))
        val payloadVersion = (payload as? JsonObject)?.get("schemaVersion")?.jsonPrimitive?.content?.toIntOrNull()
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
        val formatVersion = envelope.getValue("formatVersion").jsonPrimitive.content.toIntOrNull()
            ?: throw SerializationException("formatVersion must be an integer")
        if (formatVersion != FORMAT_VERSION) {
            throw UnsupportedSchemaVersionException("canonical-envelope", formatVersion)
        }
        val actualType = envelope.getValue("objectType").jsonPrimitive.content
        if (actualType != objectType) {
            throw SerializationException("Expected $objectType but received $actualType")
        }
        val schemaVersion = envelope.getValue("schemaVersion").jsonPrimitive.content.toIntOrNull()
            ?: throw SerializationException("schemaVersion must be an integer")
        validateSchemaVersion(schemaVersion)

        val payload = canonicalize(envelope.getValue("payload"))
        val payloadVersion = (payload as? JsonObject)?.get("schemaVersion")?.jsonPrimitive?.content?.toIntOrNull()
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
        val suppliedFingerprint = envelope.getValue("sha256").jsonPrimitive.content
        if (!constantTimeEquals(expectedFingerprint, suppliedFingerprint)) {
            throw SerializationException("Canonical record SHA-256 integrity check failed")
        }
        return CanonicalJson.instance.decodeFromJsonElement(serializer, payload)
    }

    private fun validateSchemaVersion(version: Int) {
        if (version != SUPPORTED_SCHEMA_VERSION) {
            throw UnsupportedSchemaVersionException(objectType, version)
        }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }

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
