package com.bennoura.laya.safety

import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Restart-safe anti-replay guard. Each accepted sequence is committed by atomic
 * replacement before accept() returns true. Corrupt state fails closed.
 */
public data class SequenceReplayGuardConfig(
    public val maximumPayloadBytes: Int = 16 * 1024 * 1024,
    public val maximumSessions: Int = 100_000
) {
    init {
        require(maximumPayloadBytes > 0)
        require(maximumSessions > 0)
    }
}

private object ReplayFileLocks {
    private val locks = ConcurrentHashMap<Path, ReentrantLock>()
    fun lockFor(path: Path): ReentrantLock = locks.computeIfAbsent(path) { ReentrantLock() }
}

public class FileBackedSequenceReplayGuard(
    private val stateFile: Path,
    private val config: SequenceReplayGuardConfig = SequenceReplayGuardConfig()
) : SequenceReplayGuard {
    private val normalizedStateFile = stateFile.toAbsolutePath().normalize()
    private val lock = ReplayFileLocks.lockFor(normalizedStateFile)

    init { load() }

    override fun accept(sessionId: String, sequenceNumber: Long): Boolean = lock.withLock {
        require(sessionId.isNotBlank())
        require(sequenceNumber >= 0L)
        val parent = requireNotNull(normalizedStateFile.parent)
        Files.createDirectories(parent)
        val lockPath = normalizedStateFile.resolveSibling(normalizedStateFile.fileName.toString() + ".lock")
        FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                val current = load()
                val previous = current[sessionId]
                if (previous != null && sequenceNumber <= previous) return@withLock false
                val candidate = LinkedHashMap(current)
                candidate[sessionId] = sequenceNumber
                persist(candidate)
                true
            }
        }
    }

    private fun load(): MutableMap<String, Long> {
        if (!Files.exists(normalizedStateFile)) return linkedMapOf()
        try {
            DataInputStream(Files.newInputStream(normalizedStateFile, StandardOpenOption.READ)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) {
                    throw IllegalStateException("Unsupported anti-replay state format")
                }
                val payloadSize = input.readInt()
                require(payloadSize in 0..config.maximumPayloadBytes) { "Invalid anti-replay payload length" }
                val payload = ByteArray(payloadSize)
                input.readFully(payload)
                val storedDigest = ByteArray(DIGEST_BYTES)
                input.readFully(storedDigest)
                require(input.read() == -1) { "Trailing bytes in anti-replay state" }
                val actualDigest = MessageDigest.getInstance("SHA-256").digest(payload)
                require(MessageDigest.isEqual(storedDigest, actualDigest)) { "Anti-replay state checksum mismatch" }
                DataInputStream(ByteArrayInputStream(payload)).use { body ->
                    val count = body.readInt()
                    require(count in 0..config.maximumSessions) { "Invalid anti-replay session count" }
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
        require(values.size <= config.maximumSessions) {
            "Anti-replay session count exceeds configured maximum"
        }
        val buffer = ByteArrayOutputStream(minOf(config.maximumPayloadBytes, 8_192))
        val boundedOutput = object : java.io.OutputStream() {
            override fun write(value: Int) {
                require(buffer.size() < config.maximumPayloadBytes) {
                    "Anti-replay payload exceeds configured maximum size"
                }
                buffer.write(value)
            }

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                require(length <= config.maximumPayloadBytes - buffer.size()) {
                    "Anti-replay payload exceeds configured maximum size"
                }
                buffer.write(bytes, offset, length)
            }
        }
        DataOutputStream(boundedOutput).use { body ->
            body.writeInt(values.size)
            values.toSortedMap().forEach { (session, sequence) ->
                body.writeUTF(session)
                body.writeLong(sequence)
            }
            body.flush()
        }
        val payloadBytes = buffer.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(payloadBytes)
        val absolute = normalizedStateFile
        val parent = requireNotNull(absolute.parent)
        Files.createDirectories(parent)
        val prefix = absolute.fileName.toString().padEnd(3, '_')
        val temp = Files.createTempFile(parent, prefix, ".pending")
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
            FileChannel.open(parent, StandardOpenOption.READ).use { it.force(true) }
        } finally {
            Files.deleteIfExists(temp)
        }
    }


    private companion object {
        const val MAGIC: Int = 0x4C415952
        const val VERSION: Int = 2
        const val DIGEST_BYTES: Int = 32
    }
}
