package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CognitiveWorkingMemoryBufferTest {
    private val t0 = Instant.parse("2026-12-11T10:00:00Z")

    private fun item(
        id: Int,
        priority: Int,
        createdOffset: Long,
        expiryOffset: Long
    ) = CognitiveWorkingMemoryItem(
        id = CognitiveId.parse("00000000-0000-0000-0000-${id.toString().padStart(12, '0')}"),
        kind = WorkingMemoryItemKind.RECALL,
        subsystem = WorkingMemorySubsystem.EPISODIC_BUFFER,
        content = "item-$id",
        relatedRecordIds = emptyList(),
        createdAt = t0.plusSeconds(createdOffset),
        expiresAt = t0.plusSeconds(expiryOffset),
        priority = priority
    )

    @Test
    fun mapsPerceptualLexicalGoalAndRecallItemsToDistinctFunctionalSubsystems() {
        val mappings = listOf(
            WorkingMemoryItemKind.PERCEPTUAL_CUE to WorkingMemorySubsystem.VISUOSPATIAL_SKETCHPAD,
            WorkingMemoryItemKind.LEXICAL_CUE to WorkingMemorySubsystem.PHONOLOGICAL_LOOP,
            WorkingMemoryItemKind.ACTIVE_OBJECTIVE to WorkingMemorySubsystem.CENTRAL_EXECUTIVE,
            WorkingMemoryItemKind.ACTIVE_INTENTION to WorkingMemorySubsystem.CENTRAL_EXECUTIVE,
            WorkingMemoryItemKind.RECALL to WorkingMemorySubsystem.EPISODIC_BUFFER
        )
        mappings.forEach { (kind, subsystem) ->
            CognitiveWorkingMemoryItem(
                id = item(1, 1, 0, 100).id,
                kind = kind,
                subsystem = subsystem,
                content = "active item",
                relatedRecordIds = emptyList(),
                createdAt = t0,
                expiresAt = t0.plusSeconds(100)
            )
        }
        assertFailsWith<IllegalArgumentException> {
            CognitiveWorkingMemoryItem(
                id = item(2, 1, 0, 100).id,
                kind = WorkingMemoryItemKind.LEXICAL_CUE,
                subsystem = WorkingMemorySubsystem.VISUOSPATIAL_SKETCHPAD,
                content = "wrong subsystem",
                relatedRecordIds = emptyList(),
                createdAt = t0,
                expiresAt = t0.plusSeconds(100)
            )
        }
    }

    @Test
    fun requiresAnExplicitPositiveCapacity() {
        assertFailsWith<IllegalArgumentException> { CognitiveWorkingMemoryBuffer(0) }
        assertFailsWith<IllegalArgumentException> { CognitiveWorkingMemoryBuffer(-1) }
    }

    @Test
    fun evictsLowestPriorityAndUsesStableTieBreakers() {
        val buffer = CognitiveWorkingMemoryBuffer(capacity = 2)
        buffer.upsert(item(1, priority = 1, createdOffset = 1, expiryOffset = 100), t0.plusSeconds(2))
        buffer.upsert(item(2, priority = 1, createdOffset = 2, expiryOffset = 100), t0.plusSeconds(2))

        val result = buffer.upsert(item(3, priority = 2, createdOffset = 3, expiryOffset = 100), t0.plusSeconds(3))

        assertTrue(result.retained)
        assertEquals(
            listOf(item(3, 2, 3, 100).id, item(2, 1, 2, 100).id),
            result.items.map { it.id }
        )
        assertEquals(listOf(item(1, 1, 1, 100).id), result.evictedIds)
    }

    @Test
    fun incomingItemCanBeRejectedByDeterministicCapacityPolicy() {
        val buffer = CognitiveWorkingMemoryBuffer(capacity = 1)
        buffer.upsert(item(1, priority = 5, createdOffset = 1, expiryOffset = 100), t0.plusSeconds(2))

        val result = buffer.upsert(item(2, priority = 1, createdOffset = 3, expiryOffset = 100), t0.plusSeconds(3))

        assertFalse(result.retained)
        assertEquals(listOf(item(2, 1, 3, 100).id), result.evictedIds)
        assertEquals(listOf(item(1, 5, 1, 100).id), result.items.map { it.id })
    }

    @Test
    fun expirationUsesOnlyInjectedAsOfAndExpiresAtBoundary() {
        val buffer = CognitiveWorkingMemoryBuffer(capacity = 3)
        val expiring = item(1, priority = 1, createdOffset = 0, expiryOffset = 10)
        buffer.upsert(expiring, t0)

        assertEquals(1, buffer.snapshot(t0.plusSeconds(9)).size)
        assertTrue(buffer.snapshot(t0.plusSeconds(10)).isEmpty())
    }

    @Test
    fun expiredIncomingItemIsNotRetained() {
        val buffer = CognitiveWorkingMemoryBuffer(capacity = 2)
        val result = buffer.upsert(item(1, 1, 0, 0), t0)
        assertFalse(result.retained)
        assertEquals(1, result.expiredIds.size)
        assertTrue(result.items.isEmpty())
    }

    @Test
    fun replacementAndRemovalAreSessionLocal() {
        val buffer = CognitiveWorkingMemoryBuffer(capacity = 2)
        val original = item(1, 1, 1, 100)
        val replacement = original.copy(content = "updated", priority = 4)
        buffer.upsert(original, t0.plusSeconds(2))
        val result = buffer.upsert(replacement, t0.plusSeconds(3))

        assertEquals(1, result.items.size)
        assertEquals("updated", result.items.single().content)
        assertTrue(buffer.remove(original.id))
        assertFalse(buffer.remove(original.id))
        assertTrue(buffer.snapshot(t0.plusSeconds(4)).isEmpty())
    }

    @Test
    fun rejectsFutureCreatedAtRelativeToExplicitEvaluationTime() {
        val buffer = CognitiveWorkingMemoryBuffer(capacity = 1)
        assertFailsWith<IllegalArgumentException> {
            buffer.upsert(item(1, 1, 5, 100), t0)
        }
    }
}
