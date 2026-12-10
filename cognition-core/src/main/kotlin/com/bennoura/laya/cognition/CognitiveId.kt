package com.bennoura.laya.cognition

import java.util.Locale
import java.util.UUID

/**
 * Stable identity for cognitive-domain objects.
 *
 * This identity is independent from database row IDs and platform storage.
 * Existing MemoryTrace identifiers are not converted implicitly.
 */
@JvmInline
value class CognitiveId private constructor(val value: String) {
    companion object {
        fun generate(): CognitiveId = CognitiveId(UUID.randomUUID().toString())

        fun parse(raw: String): CognitiveId {
            val normalized = raw.trim().lowercase(Locale.ROOT)
            require(normalized.isNotEmpty()) { "CognitiveId must not be blank" }
            val parsed = UUID.fromString(normalized)
            require(parsed.toString() == normalized) { "CognitiveId must be a canonical UUID" }
            return CognitiveId(normalized)
        }
    }

    override fun toString(): String = value
}
