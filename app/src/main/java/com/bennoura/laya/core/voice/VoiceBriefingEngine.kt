package com.bennoura.laya.core.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

class VoiceBriefingEngine(context: Context) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null

    fun speakFrench(text: String) {
        if (text.isBlank()) return
        if (tts != null) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "laya_briefing")
            return
        }
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.FRENCH
                tts?.setSpeechRate(1.05f)
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "laya_briefing")
            }
        }
    }

    fun stopAndRelease() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
