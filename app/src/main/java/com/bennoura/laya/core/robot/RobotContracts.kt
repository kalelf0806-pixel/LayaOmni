package com.bennoura.laya.core.robot

/**
 * ÉTAPE 6 — Contrats « Plug-and-Play » pour un futur corps robotique.
 *
 * Le cerveau (routeur, mémoire, compétences) ne connaît QUE ces
 * interfaces. Il ne touche jamais directement à une API Android
 * (caméra, micro, TTS, moteurs) : tout passe par [RobotBody].
 *
 * Conséquence : tout l'entraînement cérébral, la mémoire et les
 * compétences accumulés sur téléphone sont directement réutilisables
 * sur un robot — il suffit de fournir une autre implémentation de
 * [RobotBody] (capteurs et actionneurs du robot), sans toucher au
 * cerveau. L'implémentation Android actuelle est [AndroidRobotBody]
 * (voir `core/robot/android/`).
 */

// ------------------------------------------------------------------
// Capteurs
// ------------------------------------------------------------------

data class VisionFrame(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val timestampMs: Long = System.currentTimeMillis()
)

/** Capteur de vision (caméra du téléphone, caméra du robot, ...). */
interface VisionSensor {
    val isAvailable: Boolean
    /** Nombre de caméras énumérées (0 si aucune, ou capteur sans énumération). */
    val cameraCount: Int get() = 0
    suspend fun captureFrame(): VisionFrame?
}

/** Capteur audio (microphone) : enregistre un extrait brut. */
interface AudioSensor {
    val isAvailable: Boolean
    suspend fun recordOnce(maxDurationMs: Long = 5000L): ByteArray?
}

// ------------------------------------------------------------------
// Actionneurs
// ------------------------------------------------------------------

/** Actionneur de parole (synthèse vocale). */
interface SpeechActuator {
    val isAvailable: Boolean
    suspend fun speak(text: String, lang: String = "fr-FR"): Boolean
    fun stop()
}

enum class MobilityDirection { FORWARD, BACKWARD, LEFT, RIGHT, STOP }

data class MobilityCommand(
    val direction: MobilityDirection,
    val speed: Float = 0.5f,
    val durationMs: Long = 1000L
)

/** Actionneur de mobilité (roues, jambes, ...). Absent sur téléphone. */
interface MobilityActuator {
    val isAvailable: Boolean
    suspend fun move(command: MobilityCommand): Boolean
    suspend fun stop(): Boolean
}

// ------------------------------------------------------------------
// Corps : l'ensemble des capteurs et actionneurs d'un hôte.
// ------------------------------------------------------------------

interface RobotBody {
    val vision: VisionSensor
    val audio: AudioSensor
    val speech: SpeechActuator
    val mobility: MobilityActuator
}
