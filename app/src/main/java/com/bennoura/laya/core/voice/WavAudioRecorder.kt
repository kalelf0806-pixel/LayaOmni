package com.bennoura.laya.core.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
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
    private var mediaRecorder: MediaRecorder? = null
    private var outFile: File? = null

    fun isRecording(): Boolean = recording

    fun start(destFile: File, compressedM4a: Boolean = true): Result<Unit> {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return Result.failure(SecurityException("Permission Microphone requise."))
        }
        if (recording) return Result.success(Unit)
        destFile.parentFile?.mkdirs()

        if (compressedM4a) {
            val res = runCatching {
                val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(appContext)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }
                mr.setAudioSource(MediaRecorder.AudioSource.MIC)
                mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                mr.setAudioSamplingRate(16_000)
                mr.setAudioChannels(1)
                mr.setAudioEncodingBitRate(24_000)
                mr.setOutputFile(destFile.absolutePath)
                mr.prepare()
                mr.start()
                mediaRecorder = mr
                outFile = destFile
                recording = true
            }
            if (res.isSuccess) return Result.success(Unit)
            runCatching { mediaRecorder?.release() }
            mediaRecorder = null
        }

        // Fallback ou mode Local strict (PCM WAV 16kHz mono)
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(4096)

        val ar = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
        if (ar.state != AudioRecord.STATE_INITIALIZED) {
            ar.release()
            return Result.failure(IllegalStateException("Micro indisponible (AudioRecord non initialisé)."))
        }

        outFile = destFile
        recording = true
        ar.startRecording()

        workerThread = thread(start = true, name = "LayaWavRec") {
            val buf = ByteArray(minBuf)
            var totalBytes = 0
            try {
                FileOutputStream(destFile).use { fos ->
                    fos.write(ByteArray(44))
                    while (recording) {
                        val n = ar.read(buf, 0, buf.size)
                        if (n > 0) {
                            fos.write(buf, 0, n)
                            totalBytes += n
                        }
                    }
                }
                writeWavHeader(destFile, totalBytes, sampleRate)
            } finally {
                runCatching { ar.stop() }
                runCatching { ar.release() }
            }
        }
        return Result.success(Unit)
    }

    fun stop(): File? {
        recording = false
        mediaRecorder?.let { mr ->
            runCatching { mr.stop() }
            runCatching { mr.release() }
            mediaRecorder = null
            return outFile?.takeIf { it.exists() && it.length() > 400 }
        }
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
