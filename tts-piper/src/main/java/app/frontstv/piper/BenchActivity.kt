package app.frontstv.piper

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import kotlin.concurrent.thread

/**
 * Voice benchmark: `adb shell am start -n app.frontstv/app.frontstv.piper.BenchActivity`
 * Times every voice found in assets or /sdcard/Android/data/app.frontstv/files/voices and logs
 * the real-time factor (synthesis time / audio duration; below 1.0 means faster than speech).
 * Results go to logcat tag "TtsBench" and to bench.txt in the external files dir.
 */
class BenchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tv = TextView(this).apply { textSize = 18f; setPadding(48, 48, 48, 48) }
        setContentView(tv)
        val only = intent.getStringExtra("voice")
        val threads = intent.getIntExtra("threads", 4)
        thread {
            val lines = mutableListOf<String>()
            fun log(s: String) { Log.i("TtsBench", s); lines += s; runOnUiThread { tv.text = lines.joinToString("\n") } }
            log("cores=${Runtime.getRuntime().availableProcessors()} threads=$threads")
            for (v in Piper.voices(this).filter { only == null || it.id.contains(only) }) {
                try {
                    val t0 = System.nanoTime()
                    val eng = Piper.open(this, v, threads)
                    val load = (System.nanoTime() - t0) / 1e9
                    eng.synth("Warm up.", 1f)
                    var synth = 0.0; var audio = 0.0
                    for (s in SAMPLES) {
                        val a = System.nanoTime()
                        val pcm = eng.synth(s, 1f)
                        synth += (System.nanoTime() - a) / 1e9
                        audio += pcm.size.toDouble() / eng.sampleRate
                    }
                    eng.close()
                    log("%-42s load %.1fs  audio %.1fs  synth %.1fs  RTF %.2f".format(v.id, load, audio, synth, synth / audio))
                } catch (t: Throwable) {
                    log("${v.id}: FAILED ${t.message}")
                }
            }
            log("done")
            runCatching { java.io.File(getExternalFilesDir(null), "bench.txt").writeText(lines.joinToString("\n")) }
        }
    }

    companion object {
        val SAMPLES = listOf(
            "The Taiwan Strait is one of the most dangerous flashpoints on earth.",
            "In recent weeks, artificial intelligence has garnered a lot of press for advancing the field of mathematics, but its use on the battlefield raises harder questions.",
            "Sudan's army has retaken the capital, yet the Rapid Support Forces still control much of Darfur, and the humanitarian situation continues to deteriorate.",
        )
    }
}
