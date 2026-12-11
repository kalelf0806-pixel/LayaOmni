package com.bennoura.laya.cognition

import java.time.Instant

/** Baddeley-inspired functional component of the active session buffer. */
public enum class WorkingMemorySubsystem {
    CENTRAL_EXECUTIVE,
    PHONOLOGICAL_LOOP,
    VISUOSPATIAL_SKETCHPAD,
    EPISODIC_BUFFER
}

public enum class WorkingMemoryItemKind {
    PERCEPTUAL_CUE,
    LEXICAL_CUE,
    ACTIVE_OBJECTIVE,
    ACTIVE_INTENTION,
    RECALL
}

/** Session-local content and references; never a durable-memory record. */
public data class CognitiveWorkingMemoryItem(
    public val id: CognitiveId,
    public val kind: WorkingMemoryItemKind,
    public val subsystem: WorkingMemorySubsystem,
    public val content: String,
    public val relatedRecordIds: List<CognitiveId>,
    public val createdAt: Instant,
    public val expiresAt: Instant,
    public val priority: Int = 0
) {
    init {
        require(content.isNotBlank()) { "Working-memory content must not be blank" }
        val expectedSubsystem = when (kind) {
            WorkingMemoryItemKind.PERCEPTUAL_CUE -> WorkingMemorySubsystem.VISUOSPATIAL_SKETCHPAD
            WorkingMemoryItemKind.LEXICAL_CUE -> WorkingMemorySubsystem.PHONOLOGICAL_LOOP
            WorkingMemoryItemKind.ACTIVE_OBJECTIVE,
            WorkingMemoryItemKind.ACTIVE_INTENTION -> WorkingMemorySubsystem.CENTRAL_EXECUTIVE
            WorkingMemoryItemKind.RECALL -> WorkingMemorySubsystem.EPISODIC_BUFFER
        }
        require(subsystem == expectedSubsystem) {
            "Working-memory item kind $kind must use subsystem $expectedSubsystem"
        }
        require(!expiresAt.isBefore(createdAt)) { "Working-memory expiry cannot precede creation" }
        require(relatedRecordIds.distinct().size == relatedRecordIds.size) {
            "Working-memory references must be unique"
        }
    }
}

public data class WorkingMemoryUpdate(
    public val retained: Boolean,
    public val evictedIds: List<CognitiveId>,
    public val expiredIds: List<CognitiveId>,
    public val items: List<CognitiveWorkingMemoryItem>
)

/**
 * Explicitly bounded session memory. Expiry uses only caller-supplied asOf.
 * Eviction retains higher priority, then newer creation time, then smaller stable ID.
 * No clock, scheduler, persistence or automatic durable-memory promotion is involved.
 */
public class CognitiveWorkingMemoryBuffer(
    public val capacity: Int
) {
    private val activeItems = linkedMapOf<CognitiveId, CognitiveWorkingMemoryItem>()

    init {
        require(capacity > 0) { "Working-memory capacity must be positive" }
    }

    public fun upsert(item: CognitiveWorkingMemoryItem, asOf: Instant): WorkingMemoryUpdate {
        require(!item.createdAt.isAfter(asOf)) {
            "A working-memory item cannot become active before its creation instant"
        }
        val expired = expireAt(asOf).toMutableList()
        activeItems[item.id] = item
        if (!item.expiresAt.isAfter(asOf)) {
            activeItems.remove(item.id)
            expired += item.id
            return WorkingMemoryUpdate(
                retained = false,
                evictedIds = emptyList(),
                expiredIds = expired.distinct().sortedBy { it.value },
                items = snapshot(asOf)
            )
        }

        val ranked = activeItems.values.sortedWith(RETENTION_ORDER)
        val retainedIds = ranked.take(capacity).map { it.id }.toSet()
        val evicted = activeItems.keys.filter { it !in retainedIds }
        evicted.forEach(activeItems::remove)
        return WorkingMemoryUpdate(
            retained = item.id in retainedIds,
            evictedIds = evicted.sortedBy { it.value },
            expiredIds = expired.distinct().sortedBy { it.value },
            items = snapshot(asOf)
        )
    }

    /** Returns active items and removes entries expiring at or before asOf. */
    public fun snapshot(asOf: Instant): List<CognitiveWorkingMemoryItem> {
        expireAt(asOf)
        return activeItems.values.sortedWith(DISPLAY_ORDER)
    }

    public fun remove(id: CognitiveId): Boolean = activeItems.remove(id) != null

    public fun clear(): Unit {
        activeItems.clear()
    }

    private fun expireAt(asOf: Instant): List<CognitiveId> {
        val expired = activeItems.values
            .filter { !it.expiresAt.isAfter(asOf) }
            .map { it.id }
            .sortedBy { it.value }
        expired.forEach(activeItems::remove)
        return expired
    }

    private companion object {
        val RETENTION_ORDER: Comparator<CognitiveWorkingMemoryItem> =
            compareByDescending<CognitiveWorkingMemoryItem> { it.priority }
                .thenByDescending { it.createdAt }
                .thenBy { it.id.value }

        val DISPLAY_ORDER: Comparator<CognitiveWorkingMemoryItem> =
            compareByDescending<CognitiveWorkingMemoryItem> { it.priority }
                .thenByDescending { it.createdAt }
                .thenBy { it.id.value }
    }
}
