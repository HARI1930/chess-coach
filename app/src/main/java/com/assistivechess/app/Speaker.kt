package com.assistivechess.app

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Thin wrapper over Android TextToSpeech that queues text until the engine is ready. */
class Speaker(context: Context) : TextToSpeech.OnInitListener {
    private val tts = TextToSpeech(context.applicationContext, this)
    @Volatile private var ready = false
    private val pending = ArrayList<String>()
    private var counter = 0

    /** 1.0 = normal speed. */
    var rate: Float = 1.0f

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        val preferred = if (Locale.getDefault().language == "en") Locale.getDefault() else Locale.US
        val result = tts.setLanguage(preferred)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) tts.setLanguage(Locale.US)
        ready = true
        synchronized(pending) {
            pending.forEach { say(it, false) }
            pending.clear()
        }
    }

    fun speak(text: String, interrupt: Boolean = false) {
        if (!ready) {
            synchronized(pending) { pending += text }
            return
        }
        say(text, interrupt)
    }

    private fun say(text: String, interrupt: Boolean) {
        tts.setSpeechRate(rate)
        tts.speak(text, if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "coach-${counter++}")
    }

    fun isSpeaking(): Boolean = ready && tts.isSpeaking

    fun stop() { if (ready) tts.stop() }

    fun shutdown() = tts.shutdown()
}
