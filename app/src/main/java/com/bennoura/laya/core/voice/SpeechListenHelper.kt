package com.bennoura.laya.core.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

class SpeechListenHelper(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var lastPartial: String = ""
    private var activeResultCb: ((String) -> Unit)? = null

    fun startListening(
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
        requireOnDevice: Boolean = false
    ) {
        mainHandler.post {
            cleanupRecognizer()
            lastPartial = ""
            activeResultCb = onResult

            val sr = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext) ->
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                requireOnDevice -> {
                    onError("Reconnaissance vocale hors-ligne indisponible sur cet appareil (Android 12+ et service on-device requis).")
                    return@post
                }
                SpeechRecognizer.isRecognitionAvailable(appContext) ->
                    SpeechRecognizer.createSpeechRecognizer(appContext)
                else -> {
                    onError("Reconnaissance vocale Android indisponible (vérifie micro de l'app Google).")
                    return@post
                }
            }
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(partialResults: Bundle?) {
                    val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                    if (p.isNotBlank()) lastPartial = p
                }
                override fun onError(error: Int) {
                    if (lastPartial.isNotBlank()) {
                        val rescued = lastPartial
                        lastPartial = ""
                        activeResultCb?.invoke(rescued)
                        activeResultCb = null
                    } else {
                        val hint = when (error) {
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Autorise le micro pour l'app Google dans Paramètres Android."
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Aucune parole détectée."
                            else -> "Micro arrêté (code $error) — vérifie micro app Google."
                        }
                        onError(hint)
                    }
                    cleanupRecognizer()
                }
                override fun onResults(results: Bundle?) {
                    val txt = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                        .ifBlank { lastPartial }
                    lastPartial = ""
                    val cb = activeResultCb
                    activeResultCb = null
                    cleanupRecognizer()
                    if (txt.isNotBlank()) cb?.invoke(txt) else onError("Aucune parole détectée.")
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fr-FR")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            runCatching { sr.startListening(intent) }.onFailure {
                onError("Impossible de démarrer le micro : ${it.message}")
                cleanupRecognizer()
            }
        }
    }

    fun stop() {
        mainHandler.post {
            if (lastPartial.isNotBlank()) {
                val rescued = lastPartial
                lastPartial = ""
                activeResultCb?.invoke(rescued)
                activeResultCb = null
            }
            cleanupRecognizer()
        }
    }

    private fun cleanupRecognizer() {
        runCatching { recognizer?.cancel(); recognizer?.destroy() }
        recognizer = null
    }
}
