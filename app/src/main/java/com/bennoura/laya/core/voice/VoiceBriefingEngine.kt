package com.bennoura.laya.core.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

class VoiceBriefingEngine(context: Context) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    @Volatile private var onDoneCallback: (() -> Unit)? = null

    private fun cleanForSpeech(raw: String): String = raw
        .replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), " Bloc de code affiché à l'écran. ")
        .replace(Regex("[*#`~_>|]+"), " ")
        .replace(Regex("\\[([^\\]]+)\\]\[^)]+\"), "$1")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun configureBestFrenchVoice(engine: TextToSpeech) {
        engine.language = Locale.FRANCE
        engine.setSpeechRate(1.02f)
        val bestVoice = runCatching {
            engine.voices
                ?.filter { it.locale.language == "fr" && !it.isNetworkConnectionRequired }
                ?.maxByOrNull { v ->
                    var score = v.quality
                    if (v.locale.country.equals("FR", true)) score += 100
                    if ("network" !in v.name.lowercase()) score += 50
                    score
                }
        }.getOrNull()
        if (bestVoice != null && bestVoice.quality >= Voice.QUALITY_NORMAL) {
            runCatching { engine.voice = bestVoice }
        }
    }

    fun speakFrench(text: String, onComplete: (() -> Unit)? = null) {
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) { onComplete?.invoke(); return }
        onDoneCallback = onComplete
        if (tts != null) {
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "laya_utt")
            return
        }
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.let { configureBestFrenchVoice(it) }
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { onDoneCallback?.invoke() }
                    @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { onDoneCallback?.invoke() }
                })
                tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "laya_utt")
            } else onDoneCallback?.invoke()
        }
    }

    fun stopOnly() { onDoneCallback = null; runCatching { tts?.stop() } }
    fun stopAndRelease() { onDoneCallback = null; runCatching { tts?.stop(); tts?.shutdown() }; tts = null }
}
