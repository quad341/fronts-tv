package app.frontstv.tts

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** "system" build: the device's own text-to-speech engine (no GPL code, no bundled voices). */
object FlavorVoices {
    val provider: LocalVoices = SystemVoices
}

object SystemVoices : LocalVoices {
    private const val ID = "system"

    override fun list(ctx: Context): List<Voice> {
        val engines = ctx.packageManager.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
        if (engines.isEmpty()) return emptyList()
        val label = engines.first().loadLabel(ctx.packageManager).toString()
        return listOf(Voice(ID, "$label (this device)"))
    }

    override fun open(ctx: Context, v: Voice): TtsEngine = SystemEngine(ctx.applicationContext)

    /**
     * Wraps android.speech.tts so it fits the reader's pipeline: each sentence is rendered to a
     * WAV file and returned as PCM, which keeps read-along timing identical to other voices.
     */
    private class SystemEngine(private val ctx: Context) : TtsEngine {
        private val ready = CountDownLatch(1)
        private var ok = false
        private val tts = TextToSpeech(ctx) { status -> ok = status == TextToSpeech.SUCCESS; ready.countDown() }
        @Volatile override var sampleRate = 22050; private set
        private var n = 0

        override fun synth(text: String, speed: Float): FloatArray {
            check(ready.await(10, TimeUnit.SECONDS) && ok) { "The device's text-to-speech engine isn't available" }
            val id = "u${n++}"
            val out = File(ctx.cacheDir, "tts-$id.wav")
            val done = CountDownLatch(1)
            var error = false
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { if (utteranceId == id) done.countDown() }
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { error = true; done.countDown() }
            })
            tts.setSpeechRate(speed)
            tts.synthesizeToFile(text, Bundle(), out, id)
            check(done.await(30, TimeUnit.SECONDS) && !error) { "Speech synthesis failed" }
            return try {
                val (pcm, rate) = wavToFloat(out.readBytes())
                sampleRate = rate
                pcm
            } finally { out.delete() }
        }

        override fun close() = tts.shutdown()
    }
}
