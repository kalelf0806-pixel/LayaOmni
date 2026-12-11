package com.bennoura.laya.safety

import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Restart-safe anti-replay guard. Each accepted sequence is committed by atomic
 * replacement before accept() returns true. Corrupt state fails closed.
 */
public class FileBackedSequenceReplayGuard(private val stateFile: Path) : SequenceReplayGuard {
    private val lock: Any = Any()
    private var highest: MutableMap<String, Long> = load()

    override fun accept(sessionId: String, sequenceNumber: Long): Boolean = synchronized(lock) {
        require(sessionId.isNotBlank())
        require(sequenceNumber >= 0L)
        val previous = highest[sessionId]
        if (previous != null && sequenceNumber <= previous) return false
        val candidate = LinkedHashMap(highest)
        candidate[sessionId] = sequenceNumber
        persist(candidate)
        highest = candidate
        true
    }

    private fun load(): MutableMap<String, Long> {
        if (!Files.exists(stateFile)) return linkedMapOf()
        try {
            DataInputStream(Files.newInputStream(stateFile, StandardOpenOption.READ)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) {
                    throw IllegalStateException("Unsupported anti-replay state format")
                }
                val count = input.readInt()
                require(count in 0..MAX_SESSIONS) { "Invalid anti-replay session count" }
                val result = linkedMapOf<String, Long>()
                repeat(count) {
                    val session = input.readUTF()
                    val sequence = input.readLong()
                    require(session.isNotBlank() && sequence >= 0L)
                    require(result.put(session, sequence) == null) { "Duplicate anti-replay session" }
                }
                require(input.read() == -1) { "Trailing bytes in anti-replay state" }
                return result
            }
        } catch (failure: Exception) {
            throw IllegalStateException("Anti-replay state is corrupt; refusing to reset sequence history", failure)
        }
    }

    private fun persist(values: Map<String, Long>) {
        val absolute = stateFile.toAbsolutePath()
        val parent = absolute.parent
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, absolute.fileName.toString(), ".pending")
        try {
            DataOutputStream(Files.newOutputStream(temp, StandardOpenOption.WRITE)).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeInt(values.size)
                values.toSortedMap().forEach { (session, sequence) ->
                    out.writeUTF(session); out.writeLong(sequence)
                }
                out.flush()
            }
            FileChannel.open(temp, StandardOpenOption.WRITE).use { it.force(true) }
            try {
                Files.move(temp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (unsupported: java.nio.file.AtomicMoveNotSupportedException) {
                throw IllegalStateException("Atomic anti-replay state replacement is required", unsupported)
            }
            runCatching { FileChannel.open(parent, StandardOpenOption.READ).use { it.force(true) } }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private companion object {
        const val MAGIC: Int = 0x4C415952
        const val VERSION: Int = 1
        const val MAX_SESSIONS: Int = 1_000_000
    }
}
