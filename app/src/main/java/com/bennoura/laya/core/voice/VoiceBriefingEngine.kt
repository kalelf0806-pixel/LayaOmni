package com.bennoura.laya.core.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class VoiceBriefingEngine(context: Context) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    @Volatile private var onDoneCallback: (() -> Unit)? = null

    fun speakFrench(text: String, onComplete: (() -> Unit)? = null) {
        if (text.isBlank()) { onComplete?.invoke(); return }
        onDoneCallback = onComplete
        if (tts != null) { tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "laya_utt"); return }
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.FRENCH; tts?.setSpeechRate(1.05f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { onDoneCallback?.invoke() }
                    @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { onDoneCallback?.invoke() }
                })
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "laya_utt")
            } else onDoneCallback?.invoke()
        }
    }

    fun stopOnly() { onDoneCallback = null; runCatching { tts?.stop() } }
    fun stopAndRelease() { onDoneCallback = null; runCatching { tts?.stop(); tts?.shutdown() }; tts = null }
}
