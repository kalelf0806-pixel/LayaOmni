package com.bennoura.laya.cognition

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class CognitiveIdTest {
    @Test
    fun generatedIdIsCanonicalUuid() {
        val id = CognitiveId.generate()

        assertEquals(UUID.fromString(id.value).toString(), id.value)
    }

    @Test
    fun parsingPreservesIdentity() {
        val original = CognitiveId.generate()

        assertEquals(original, CognitiveId.parse(original.value))
    }

    @Test
    fun parsingNormalizesUppercaseUuid() {
        val original = CognitiveId.generate()

        assertEquals(original, CognitiveId.parse(original.value.uppercase()))
    }

    @Test
    fun generatedIdsAreIndependent() {
        assertNotEquals(CognitiveId.generate(), CognitiveId.generate())
    }

    @Test
    fun parsingRejectsBlankAndMalformedValues() {
        assertFailsWith<IllegalArgumentException> { CognitiveId.parse(" ") }
        assertFailsWith<IllegalArgumentException> { CognitiveId.parse("not-an-id") }
        assertFailsWith<IllegalArgumentException> { CognitiveId.parse("1-1-1-1-1") }
    }
}
