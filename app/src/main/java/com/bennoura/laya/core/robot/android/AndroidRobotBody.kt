package com.bennoura.laya.core.robot.android

import com.bennoura.laya.core.robot.AudioSensor
import com.bennoura.laya.core.robot.MobilityActuator
import com.bennoura.laya.core.robot.MobilityCommand
import com.bennoura.laya.core.robot.RobotBody
import com.bennoura.laya.core.robot.SpeechActuator
import com.bennoura.laya.core.robot.VisionFrame
import com.bennoura.laya.core.robot.VisionSensor
import com.bennoura.laya.core.storage.StorageGuard
import com.bennoura.laya.core.voice.VoiceBriefingEngine
import com.bennoura.laya.core.voice.WavAudioRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * ÉTAPE 6 — Corps Android : adapte les composants Android existants
 * aux contrats du cerveau ([RobotBody]).
 *
 * - Parole : [VoiceBriefingEngine] (TTS français).
 * - Audio : [WavAudioRecorder] (microphone -> WAV temporaire dans
 *   `Download/LayaOmni/Temp/`, supprimé après lecture).
 * - Vision : indisponible sur ce téléphone (aucun pipeline caméra
 *   CameraX dans l'application) — `isAvailable = false` ; un robot
 *   (ou une future implémentation CameraX) fournira le capteur.
 * - Mobilité : absente sur téléphone — `isAvailable = false`.
 *
 * Le cerveau ne voit que les interfaces : remplacer ce fichier par
 * l'adaptateur du robot suffit à changer de corps.
 */
class AndroidSpeechActuator(private val voice: VoiceBriefingEngine) : SpeechActuator {
    override val isAvailable: Boolean = true
    override suspend fun speak(text: String, lang: String): Boolean =
        runCatching { voice.speakFrench(text.take(1000)); true }.getOrDefault(false)
    override fun stop() = voice.stopOnly()
}

class AndroidAudioSensor(
    private val recorder: WavAudioRecorder,
    private val storageGuard: StorageGuard
) : AudioSensor {
    override val isAvailable: Boolean = true
    override suspend fun recordOnce(maxDurationMs: Long): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            if (!storageGuard.isStorageReady) return@runCatching null
            val dest = File(storageGuard.tempDir, "robot_audio_${System.currentTimeMillis()}.wav")
            recorder.start(dest, compressedM4a = false).getOrThrow()
            delay(maxDurationMs.coerceIn(500L, 30_000L))
            val file = recorder.stop() ?: return@runCatching null
            val bytes = file.readBytes()
            runCatching { file.delete() }
            bytes
        }.getOrNull()
    }
}

/** Vision indisponible : aucun pipeline caméra dans cette version. */
class NoVisionSensor : VisionSensor {
    override val isAvailable: Boolean = false
    override suspend fun captureFrame(): VisionFrame? = null
}

/** Mobilité absente sur téléphone. */
class NoMobilityActuator : MobilityActuator {
    override val isAvailable: Boolean = false
    override suspend fun move(command: MobilityCommand): Boolean = false
    override suspend fun stop(): Boolean = true
}

class AndroidRobotBody(
    voiceEngine: VoiceBriefingEngine,
    wavRecorder: WavAudioRecorder,
    storageGuard: StorageGuard
) : RobotBody {
    override val vision: VisionSensor = NoVisionSensor()
    override val audio: AudioSensor = AndroidAudioSensor(wavRecorder, storageGuard)
    override val speech: SpeechActuator = AndroidSpeechActuator(voiceEngine)
    override val mobility: MobilityActuator = NoMobilityActuator()
}
