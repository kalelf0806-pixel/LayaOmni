package com.bennoura.laya.core.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

class WavAudioRecorder(private val context: Context) {
    private val appContext = context.applicationContext
    @Volatile private var recording = false
    private var workerThread: Thread? = null
    private var outFile: File? = null

    fun isRecording(): Boolean = recording

    fun start(destWav: File): Result<Unit> {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return Result.failure(SecurityException("Permission Microphone requise."))
        }
        if (recording) return Result.success(Unit)

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(4096)

        val ar = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
        if (ar.state != AudioRecord.STATE_INITIALIZED) {
            ar.release()
            return Result.failure(IllegalStateException("Micro indisponible (AudioRecord non initialisé)."))
        }

        destWav.parentFile?.mkdirs()
        outFile = destWav
        recording = true
        ar.startRecording()

        workerThread = thread(start = true, name = "LayaWavRec") {
            val buf = ByteArray(minBuf)
            var totalBytes = 0
            try {
                FileOutputStream(destWav).use { fos ->
                    fos.write(ByteArray(44)) // Placeholder en-tete WAV
                    while (recording) {
                        val n = ar.read(buf, 0, buf.size)
                        if (n > 0) {
                            fos.write(buf, 0, n)
                            totalBytes += n
                        }
                    }
                }
                writeWavHeader(destWav, totalBytes, sampleRate)
            } finally {
                runCatching { ar.stop() }
                runCatching { ar.release() }
            }
        }
        return Result.success(Unit)
    }

    fun stop(): File? {
        recording = false
        runCatching { workerThread?.join(1500) }
        workerThread = null
        return outFile?.takeIf { it.exists() && it.length() > 1000 }
    }

    private fun writeWavHeader(file: File, pcmLen: Int, sampleRate: Int) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray())
                putInt(36 + pcmLen)
                put("WAVEfmt ".toByteArray())
                putInt(16); putShort(1); putShort(1)
                putInt(sampleRate); putInt(sampleRate * 2)
                putShort(2); putShort(16)
                put("data".toByteArray())
                putInt(pcmLen)
            }
            raf.write(hdr.array())
        }
    }
}
