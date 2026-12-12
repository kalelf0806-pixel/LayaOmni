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
        .replace(Regex("""```.*?```""", RegexOption.DOT_MATCHES_ALL), " Bloc de code affiché à l'écran. ")
        .replace(Regex("""[*#`~_>|]+"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    private fun configureBestFrenchVoice(engine: TextToSpeech) {
        engine.language = Locale.FRANCE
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

    private fun bestFrenchOfflineVoice(engine: TextToSpeech): Voice? = runCatching {
        engine.voices
            ?.filter { it.locale.language == "fr" && !it.isNetworkConnectionRequired }
            ?.maxByOrNull { voice ->
                var score = voice.quality
                if (voice.locale.country.equals("FR", true)) score += 100
                if ("network" !in voice.name.lowercase()) score += 50
                score
            }
    }.getOrNull()

    fun speakFrenchOffline(
        text: String,
        onComplete: (() -> Unit)? = null,
        onUnavailable: () -> Unit
    ) {
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) { onComplete?.invoke(); return }
        onDoneCallback = onComplete
        fun speakWithLocalVoice(engine: TextToSpeech) {
            val voice = bestFrenchOfflineVoice(engine)
            if (voice == null) {
                onDoneCallback = null
                onUnavailable()
                return
            }
            runCatching { engine.voice = voice }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { onDoneCallback?.invoke() }
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) {
                    onDoneCallback?.invoke()
                }
            })
            if (engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "laya_local_utt") == TextToSpeech.ERROR) {
                onDoneCallback = null
                onUnavailable()
            }
        }
        val current = tts
        if (current != null) {
            speakWithLocalVoice(current)
        } else {
            val created = TextToSpeech(appContext) { status ->
                val ready = tts
                if (status == TextToSpeech.SUCCESS && ready != null) speakWithLocalVoice(ready)
                else {
                    onDoneCallback = null
                    onUnavailable()
                }
            }
            tts = created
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
