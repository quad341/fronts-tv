package app.frontstv.tts

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File

/** Anything that turns a sentence into mono float PCM. */
interface TtsEngine {
    val sampleRate: Int
    fun synth(text: String, speed: Float): FloatArray
    fun close() {}
}

/** A voice model directory as published by sherpa-onnx (piper/vits, kitten or kokoro). */
data class Voice(val id: String, val label: String, val dir: File, val kind: Kind, val speaker: Int = 0) {
    enum class Kind { VITS, KITTEN, KOKORO, REMOTE }
    val isRemote get() = kind == Kind.REMOTE
}

object Voices {
    private const val TAG = "Voices"

    /** Bundled voices ship in assets/voices/<id>/ and are read in place from the APK. */
    fun all(ctx: Context): List<Voice> = Remote.voices() + local(ctx)

    /** Voices that run on this device (always available; used as the fallback). */
    fun local(ctx: Context): List<Voice> {
        val out = mutableListOf<Voice>()
        val bundled = runCatching { ctx.assets.list("voices")?.toList() }.getOrNull().orEmpty()
        for (id in bundled) {
            val files = ctx.assets.list("voices/$id").orEmpty()
            out += Voice(id, prettyName(id), File(ctx.filesDir, "voices/$id"), kindOf(id, "voices.bin" in files))
        }
        // Extra voices dropped into filesDir/voices/<id>/ (adb run-as) or the external files dir.
        val extra = listOfNotNull(File(ctx.filesDir, "voices"), ctx.getExternalFilesDir("voices"))
            .flatMap { it.listFiles()?.toList().orEmpty() }.filter { it.isDirectory }
        extra.forEach { d ->
            if (out.none { it.id == d.name }) describe(d.name, d)?.let { out += it }
        }
        return out
    }

    fun describe(id: String, dir: File): Voice? {
        if (!dir.isDirectory) return null
        val hasVoices = File(dir, "voices.bin").exists()
        if (dir.listFiles()?.none { it.name.endsWith(".onnx") } != false) return null
        return Voice(id, prettyName(id), dir, kindOf(id, hasVoices))
    }

    private fun kindOf(id: String, hasVoicesBin: Boolean) = when {
        id.contains("kokoro") -> Voice.Kind.KOKORO
        hasVoicesBin -> Voice.Kind.KITTEN
        else -> Voice.Kind.VITS
    }

    private fun prettyName(id: String): String {
        Regex("""piper-en_(US|GB)-([a-z_]+)-""").find(id)?.let {
            return it.groupValues[2].replace('_', ' ').replaceFirstChar(Char::uppercase) + " (" + it.groupValues[1] + ")"
        }
        if (id.contains("kitten")) return "Kitten " + (Regex("""kitten-(\w+)-""").find(id)?.groupValues?.get(1) ?: "")
        if (id.contains("kokoro")) return "Kokoro"
        return id
    }

    /** One copy of espeak-ng-data (assets/espeak-ng-data) shared by every bundled piper voice. */
    @Synchronized
    private fun sharedEspeak(ctx: Context): File? {
        val dest = File(ctx.filesDir, "espeak-ng-data")
        val marker = File(ctx.filesDir, ".espeak-unpacked")
        if (marker.exists()) return dest
        if (ctx.assets.list("espeak-ng-data").isNullOrEmpty()) return null
        dest.deleteRecursively()
        copyAssets(ctx, "espeak-ng-data", dest)
        marker.writeText("ok")
        return dest
    }

    private fun copyAssets(ctx: Context, path: String, dest: File) {
        val kids = ctx.assets.list(path)
        if (kids.isNullOrEmpty()) {
            dest.parentFile?.mkdirs()
            ctx.assets.open(path).use { i -> dest.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
        } else {
            dest.mkdirs()
            for (k in kids) copyAssets(ctx, "$path/$k", File(dest, k))
        }
    }

    /** Unpack bundled voice + espeak data ahead of time so the first "Listen" starts fast. */
    fun warmUp(ctx: Context) { sharedEspeak(ctx) }

    fun open(ctx: Context, v: Voice, threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)): TtsEngine {
        if (v.isRemote) return Remote.engine(v)
        // Bundled voices are read straight from the APK (assets are stored uncompressed);
        // only espeak-ng-data has to exist as real files.
        val bundledPrefix = "voices/${v.id}"
        val bundled = !ctx.assets.list(bundledPrefix).isNullOrEmpty()
        val names = if (bundled) ctx.assets.list(bundledPrefix)!!.toList() else v.dir.list()!!.toList()
        fun path(n: String) = if (bundled) "$bundledPrefix/$n" else File(v.dir, n).absolutePath
        val model = path(names.filter { it.endsWith(".onnx") }.minBy { it.length })
        val tokens = path("tokens.txt")
        val data = (if (!bundled) File(v.dir, "espeak-ng-data").takeIf { it.isDirectory } else null)
            ?.absolutePath ?: sharedEspeak(ctx)?.absolutePath ?: ""
        val voices = path("voices.bin")
        val mc = when (v.kind) {
            Voice.Kind.VITS -> OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(model = model, tokens = tokens, dataDir = data),
                numThreads = threads, debug = false, provider = "cpu",
            )
            Voice.Kind.KITTEN -> OfflineTtsModelConfig(
                kitten = OfflineTtsKittenModelConfig(model = model, voices = voices, tokens = tokens, dataDir = data),
                numThreads = threads, debug = false, provider = "cpu",
            )
            Voice.Kind.REMOTE -> error("remote")
            Voice.Kind.KOKORO -> OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(model = model, voices = voices, tokens = tokens, dataDir = data),
                numThreads = threads, debug = false, provider = "cpu",
            )
        }
        val tts = OfflineTts(if (bundled) ctx.assets else null, OfflineTtsConfig(model = mc, maxNumSentences = 1))
        return object : TtsEngine {
            override val sampleRate = tts.sampleRate()
            override fun synth(text: String, speed: Float): FloatArray =
                tts.generate(text, v.speaker, speed).samples
            override fun close() = tts.release()
        }
    }
}
