package app.frontstv.tts

import android.content.Context
import app.frontstv.piper.Piper

/** "piper" build: bundled on-device neural voices from the optional :tts-piper module. */
object FlavorVoices {
    val provider: LocalVoices = object : LocalVoices {
        override fun list(ctx: Context) = Piper.voices(ctx).map { Voice(it.id, it.label) }

        override fun open(ctx: Context, v: Voice): TtsEngine {
            val pv = Piper.voices(ctx).first { it.id == v.id }
            val e = Piper.open(ctx, pv)
            return object : TtsEngine {
                override val sampleRate = e.sampleRate
                override fun synth(text: String, speed: Float) = e.synth(text, speed)
                override fun close() = e.close()
            }
        }

        override fun warmUp(ctx: Context) = Piper.warmUp(ctx)
    }
}
