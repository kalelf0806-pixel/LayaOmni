package com.bennoura.laya.safety

import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.HexFormat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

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
                val payloadSize = input.readInt()
                require(payloadSize in 0..MAX_PAYLOAD_BYTES) { "Invalid anti-replay payload length" }
                val payload = ByteArray(payloadSize)
                input.readFully(payload)
                val storedDigest = ByteArray(DIGEST_BYTES)
                input.readFully(storedDigest)
                require(input.read() == -1) { "Trailing bytes in anti-replay state" }
                val actualDigest = MessageDigest.getInstance("SHA-256").digest(payload)
                require(MessageDigest.isEqual(storedDigest, actualDigest)) { "Anti-replay state checksum mismatch" }
                DataInputStream(ByteArrayInputStream(payload)).use { body ->
                    val count = body.readInt()
                    require(count in 0..MAX_SESSIONS) { "Invalid anti-replay session count" }
                    val result = linkedMapOf<String, Long>()
                    repeat(count) {
                        val session = body.readUTF()
                        val sequence = body.readLong()
                        require(session.isNotBlank() && sequence >= 0L)
                        require(result.put(session, sequence) == null) { "Duplicate anti-replay session" }
                    }
                    require(body.read() == -1) { "Trailing anti-replay payload bytes" }
                    return result
                }
            }
        } catch (failure: Exception) {
            throw IllegalStateException("Anti-replay state is corrupt; refusing to reset sequence history", failure)
        }
    }
    private fun persist(values: Map<String, Long>) {
        val payloadBytes = ByteArrayOutputStream().use { buffer ->
            DataOutputStream(buffer).use { body ->
                body.writeInt(values.size)
                values.toSortedMap().forEach { (session, sequence) ->
                    body.writeUTF(session); body.writeLong(sequence)
                }
                body.flush()
            }
            buffer.toByteArray()
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(payloadBytes)
        val absolute = stateFile.toAbsolutePath()
        val parent = absolute.parent
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, absolute.fileName.toString(), ".pending")
        try {
            DataOutputStream(Files.newOutputStream(temp, StandardOpenOption.WRITE)).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeInt(payloadBytes.size)
                out.write(payloadBytes)
                out.write(digest)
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
        const val VERSION: Int = 2
        const val DIGEST_BYTES: Int = 32
        const val MAX_PAYLOAD_BYTES: Int = 128 * 1024 * 1024
        const val MAX_SESSIONS: Int = 1_000_000
    }
}
