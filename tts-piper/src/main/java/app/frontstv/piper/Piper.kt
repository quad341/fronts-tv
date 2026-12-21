package app.frontstv.piper

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File

/**
 * On-device neural voices via sherpa-onnx (Piper/VITS, Kitten, Kokoro model layouts).
 * Self-contained: knows nothing about the app that uses it.
 */
object Piper {

    data class PiperVoice(val id: String, val label: String, internal val dir: File?, internal val bundled: Boolean)

    class Engine internal constructor(private val tts: OfflineTts, private val speaker: Int) {
        val sampleRate: Int = tts.sampleRate()
        fun synth(text: String, speed: Float): FloatArray = tts.generate(text, speaker, speed).samples
        fun close() = tts.release()
    }

    /** Bundled voices (assets/voices/<id>) plus any dropped into filesDir/voices/<id>. */
    fun voices(ctx: Context): List<PiperVoice> {
        val out = mutableListOf<PiperVoice>()
        ctx.assets.list("voices").orEmpty().forEach { id -> out += PiperVoice(id, prettyName(id), null, true) }
        File(ctx.filesDir, "voices").listFiles()?.filter { it.isDirectory && it.list()?.any { n -> n.endsWith(".onnx") } == true }
            ?.forEach { d -> if (out.none { it.id == d.name }) out += PiperVoice(d.name, prettyName(d.name), d, false) }
        return out
    }

    fun open(ctx: Context, v: PiperVoice, threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)): Engine {
        // Bundled voices are read straight from the APK (assets are stored uncompressed);
        // only espeak-ng-data has to exist as real files.
        val prefix = "voices/${v.id}"
        val names = if (v.bundled) ctx.assets.list(prefix)!!.toList() else v.dir!!.list()!!.toList()
        fun path(n: String) = if (v.bundled) "$prefix/$n" else File(v.dir, n).absolutePath
        val model = path(names.filter { it.endsWith(".onnx") }.minBy { it.length })
        val tokens = path("tokens.txt")
        val data = (if (!v.bundled) File(v.dir, "espeak-ng-data").takeIf { it.isDirectory } else null)?.absolutePath
            ?: sharedEspeak(ctx)?.absolutePath ?: ""
        val voices = path("voices.bin")
        val mc = when {
            v.id.contains("kokoro") -> OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(model = model, voices = voices, tokens = tokens, dataDir = data),
                numThreads = threads, debug = false, provider = "cpu")
            "voices.bin" in names -> OfflineTtsModelConfig(
                kitten = OfflineTtsKittenModelConfig(model = model, voices = voices, tokens = tokens, dataDir = data),
                numThreads = threads, debug = false, provider = "cpu")
            else -> OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(model = model, tokens = tokens, dataDir = data),
                numThreads = threads, debug = false, provider = "cpu")
        }
        val tts = OfflineTts(if (v.bundled) ctx.assets else null, OfflineTtsConfig(model = mc, maxNumSentences = 1))
        return Engine(tts, 0)
    }

    /** Unpack the shared espeak phoneme data ahead of time so the first sentence starts fast. */
    fun warmUp(ctx: Context) { sharedEspeak(ctx) }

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

    private fun prettyName(id: String): String {
        Regex("""piper-en_(US|GB)-([a-z_]+)-""").find(id)?.let {
            return it.groupValues[2].replace('_', ' ').replaceFirstChar(Char::uppercase) + " (" + it.groupValues[1] + ")"
        }
        if (id.contains("kitten")) return "Kitten " + (Regex("""kitten-(\w+)-""").find(id)?.groupValues?.get(1) ?: "")
        if (id.contains("kokoro")) return "Kokoro"
        return id
    }
}
