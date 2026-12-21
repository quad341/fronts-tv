package app.frontstv.tts

import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Anything that turns a sentence into mono float PCM. */
interface TtsEngine {
    /** Sample rate of the last synthesized audio (may be learned on the first call). */
    val sampleRate: Int
    fun synth(text: String, speed: Float): FloatArray
    fun close() {}
}

/** A selectable reading voice. Remote ids look like "remote|<server url>|<voice id>". */
data class Voice(val id: String, val label: String) {
    val isRemote get() = id.startsWith("remote|")
}

/** On-device voices. Each build variant supplies one (see src/system and src/piper). */
interface LocalVoices {
    fun list(ctx: Context): List<Voice>
    fun open(ctx: Context, v: Voice): TtsEngine
    fun warmUp(ctx: Context) {}
}

object Voices {
    private val provider: LocalVoices get() = FlavorVoices.provider

    /** Network voices first (better quality when available), then on-device ones. */
    fun all(ctx: Context): List<Voice> = Remote.voices() + local(ctx)
    fun local(ctx: Context): List<Voice> = provider.list(ctx)
    fun open(ctx: Context, v: Voice): TtsEngine = if (v.isRemote) Remote.engine(v) else provider.open(ctx, v)
    fun warmUp(ctx: Context) = provider.warmUp(ctx)
}

/** 16-bit mono PCM WAV -> (floats, sample rate). Walks the chunks instead of assuming a 44-byte header. */
fun wavToFloat(b: ByteArray): Pair<FloatArray, Int> {
    val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    var rate = 22050
    var p = 12
    while (p + 8 <= b.size) {
        val id = String(b, p, 4, Charsets.US_ASCII)
        val len = bb.getInt(p + 4)
        if (id == "fmt ") rate = bb.getInt(p + 12)
        if (id == "data") {
            val n = minOf(len, b.size - p - 8) / 2
            return FloatArray(n) { i -> bb.getShort(p + 8 + i * 2) / 32768f } to rate
        }
        p += 8 + len + (len and 1)
    }
    throw java.io.IOException("bad wav")
}
