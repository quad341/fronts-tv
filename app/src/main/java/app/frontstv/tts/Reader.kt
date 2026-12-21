package app.frontstv.tts

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioFocusRequest
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Reads a [Doc] aloud with a local neural voice.
 *
 * A producer synthesizes utterances ahead of playback; a consumer streams the PCM into an
 * AudioTrack. Every chunk records the frame where it starts, so [position] can report exactly
 * which sentence is audible and how far through it we are — that drives the read-along view.
 */
@OptIn(ExperimentalCoroutinesApi::class, kotlinx.coroutines.DelicateCoroutinesApi::class)
class Reader(private val ctx: Context) {

    data class State(
        val doc: Doc? = null,
        val utterance: Int = 0,
        val playing: Boolean = false,   // user intent: playing vs paused
        val buffering: Boolean = false, // waiting on synthesis
        val finished: Boolean = false,
        val voiceLoading: Boolean = false,
        val error: String? = null,
        val speed: Float = 1.0f,
        val notice: String? = null,      // e.g. "voice server unavailable"
    ) { val active get() = doc != null }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val synthCtx = newSingleThreadContext("tts-synth")
    private val audioCtx = newSingleThreadContext("tts-audio")

    @Volatile private var engine: TtsEngine? = null
    private var engineVoice: String? = null
    @Volatile private var localEngine: TtsEngine? = null
    private var session: Job? = null
    @Volatile private var track: AudioTrack? = null

    private class Mark(val utterance: Int, val startFrame: Long, val frames: Long)

    /** Called when a document has been read to the end (used for article autoplay). */
    var onFinished: ((Doc) -> Unit)? = null

    // Synthesized audio for the current doc, so jumping back is instant (bounded LRU).
    private var cacheDoc: String? = null
    private val cache = object : LinkedHashMap<Int, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, FloatArray>?) = size > CACHE_UTTERANCES
    }
    private var cacheRate = 0
    private val marks = CopyOnWriteArrayList<Mark>()

    private val prefs = ctx.getSharedPreferences("reader", Context.MODE_PRIVATE)

    var voiceId: String?
        get() = prefs.getString("voice", null)
        set(v) {
            prefs.edit().putString("voice", v).apply()
            scope.launch(synthCtx) {
                engine?.let { if (it !== localEngine) it.close() }; engine = null; engineVoice = null
                // a different local voice needs a fresh local engine
                if (v != null && !v.startsWith("remote|")) { localEngine?.close(); localEngine = null }
            }
        }

    init { _state.value = _state.value.copy(speed = prefs.getFloat("speed", 1.0f)) }

    // ------------------------------------------------------------------ controls

    fun play(doc: Doc, fromUtterance: Int = 0) {
        _state.value = _state.value.copy(doc = doc, utterance = fromUtterance, playing = true, finished = false, error = null)
        restart(fromUtterance)
        ReaderService.start(ctx)
    }

    fun toggle() { if (_state.value.playing) pause() else resume() }

    fun pause() {
        if (!_state.value.active) return
        track?.pause()
        _state.value = _state.value.copy(playing = false)
        ReaderService.update(ctx)
    }

    fun resume() {
        val s = _state.value
        if (!s.active) return
        if (s.finished || session?.isActive != true) { play(s.doc!!, if (s.finished) 0 else s.utterance); return }
        if (!requestFocus()) return
        track?.play()
        _state.value = s.copy(playing = true)
        ReaderService.update(ctx)
    }

    fun stop() {
        val old = session; session = null
        scope.launch { old?.cancelAndJoin(); releaseTrack() }
        abandonFocus()
        _state.value = State(speed = _state.value.speed)
        ReaderService.stop(ctx)
    }

    fun seekUtterance(i: Int) {
        val d = _state.value.doc ?: return
        val idx = i.coerceIn(0, d.utterances.lastIndex)
        _state.value = _state.value.copy(utterance = idx, playing = true, finished = false)
        restart(idx)
    }

    fun nextParagraph() = jumpPara(+1)
    fun prevParagraph() = jumpPara(-1)

    private fun jumpPara(delta: Int) {
        val s = _state.value; val d = s.doc ?: return
        val cur = d.utterances.getOrNull(position().first)?.para ?: 0
        // "previous" restarts the current paragraph unless we're right at its start
        val target = if (delta < 0 && d.utterances.getOrNull(position().first)?.sentence != 0) cur else cur + delta
        seekUtterance(d.firstUtteranceOf(target.coerceIn(0, d.paras.lastIndex)))
    }

    fun setSpeed(speed: Float) {
        prefs.edit().putFloat("speed", speed).apply()
        val s = _state.value
        _state.value = s.copy(speed = speed)
        if (s.active && s.playing) seekUtterance(position().first)
    }

    /** (utterance index, fraction 0..1 through it) of what is audible right now. */
    fun position(): Pair<Int, Float> {
        val t = track ?: return _state.value.utterance to 0f
        val head = runCatching { t.playbackHeadPosition.toLong() and 0xffffffffL }.getOrDefault(0L)
        val m = marks.lastOrNull { it.startFrame <= head } ?: return _state.value.utterance to 0f
        val f = if (m.frames > 0) ((head - m.startFrame).toFloat() / m.frames).coerceIn(0f, 1f) else 1f
        return m.utterance to f
    }

    // ------------------------------------------------------------------ pipeline

    private class Chunk(val utterance: Int, val pcm: FloatArray, val rate: Int)

    private fun restart(from: Int) {
        val doc = _state.value.doc ?: return
        val old = session
        session = scope.launch {
            old?.cancelAndJoin()
            releaseTrack()
            marks.clear()
            if (!requestFocus()) { _state.value = _state.value.copy(playing = false); return@launch }
            val eng = try { ensureEngine() } catch (t: Throwable) {
                Log.e("Reader", "voice", t)
                _state.value = _state.value.copy(error = "Voice failed to load: ${t.message}", playing = false, voiceLoading = false)
                return@launch
            }
            val speed = _state.value.speed
            // A fast network voice can run far ahead; the on-device one only needs a little slack.
            val remote = eng !== localEngine
            val chunks = Channel<Chunk>(capacity = if (remote) 40 else 3)
            synchronized(cache) {
                if (cacheDoc != doc.id + "@" + speed + "@" + engineVoice) { cache.clear(); cacheDoc = doc.id + "@" + speed + "@" + engineVoice }
            }
            val producer = launch(synthCtx) { try {
                var e = eng
                for (i in from until doc.utterances.size) {
                    if (!isActive) break
                    val u = doc.utterances[i]
                    val text = Md.speakable(u.text)
                    val cached = synchronized(cache) { if (cacheRate == e.sampleRate) cache[i] else null }
                    var pcm = cached ?: try {
                        e.synth(text, speed).also { a -> synchronized(cache) { cacheRate = e.sampleRate; cache[i] = a } }
                    } catch (t: Throwable) {
                        if (e === localEngine) throw t
                        // Voice server went away: carry on with the on-device voice.
                        Log.w("Reader", "remote voice failed, falling back", t)
                        e = ensureLocal()
                        _state.value = _state.value.copy(notice = "Voice server unavailable — using the built-in voice")
                        e.synth(text, speed)
                    }
                    val pause = pauseAfter(doc, u)
                    pcm = pcm.copyOf(pcm.size + (e.sampleRate * pause / speed).toInt())
                    chunks.send(Chunk(i, pcm, e.sampleRate))
                }
                chunks.close()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                // Never let a voice failure crash the app: report it and stop cleanly.
                Log.e("Reader", "synthesis failed", t)
                _state.value = _state.value.copy(error = "Couldn't read aloud: ${t.message}", playing = false)
                chunks.close()
            } }
            withContext(audioCtx) {
                var written = 0L
                var t: AudioTrack? = null
                try {
                    while (isActive) {
                        val next = chunks.tryReceive().getOrNull() ?: run {
                            _state.value = _state.value.copy(buffering = true)
                            val r = chunks.receiveCatching().getOrNull()
                            _state.value = _state.value.copy(buffering = false)
                            r
                        } ?: break
                        if (t == null) {
                            t = newTrack(next.rate); track = t
                            if (_state.value.playing) t.play()
                        }
                        val pcmOut = if (next.rate == t.sampleRate) next.pcm else resample(next.pcm, next.rate, t.sampleRate)
                        marks += Mark(next.utterance, written, pcmOut.size.toLong())
                        if (_state.value.utterance != next.utterance && marks.size == 1) {
                            _state.value = _state.value.copy(utterance = next.utterance)
                        }
                        var off = 0
                        while (off < pcmOut.size && isActive) {
                            val n = t.write(pcmOut, off, pcmOut.size - off, AudioTrack.WRITE_BLOCKING)
                            if (n <= 0) break
                            off += n
                        }
                        written += pcmOut.size
                        // keep state.utterance roughly in sync for observers that don't poll position()
                        _state.value = _state.value.copy(utterance = position().first)
                    }
                    // let the tail drain
                    val tt = t
                    if (tt != null && isActive) {
                        while (isActive && (tt.playbackHeadPosition.toLong() and 0xffffffffL) < written) {
                            kotlinx.coroutines.delay(100)
                            _state.value = _state.value.copy(utterance = position().first)
                        }
                        if (isActive) {
                            _state.value = _state.value.copy(playing = false, finished = true, utterance = doc.utterances.lastIndex)
                            ReaderService.update(ctx)
                            onFinished?.invoke(doc)
                        }
                    }
                } finally {
                    producer.cancel()
                }
            }
        }
    }

    companion object { private const val CACHE_UTTERANCES = 48 }

    /** Silence after an utterance, by context — natural pacing regardless of the voice's own trimming. */
    private fun pauseAfter(doc: Doc, u: Utterance): Float {
        val kind = doc.paras[u.para].kind
        val end = u.text.trimEnd('"', '”', '’', '\'', ')', ']', ' ').lastOrNull()
        return when {
            kind == Para.Kind.TITLE -> 1.0f
            u.endsPara && (kind == Para.Kind.HEADING) -> 0.85f
            u.endsPara -> 0.7f
            Regex("""(…|\.\s?\.\s?\.)[\s"”’')\]]*$""").containsMatchIn(u.text) -> 0.65f // trailing off
            end == '?' || end == '!' -> 0.5f
            end == '.' || end == '…' -> 0.42f
            else -> 0.12f // clause break inside a long sentence
        }
    }

    private suspend fun ensureEngine(): TtsEngine = withContext(synthCtx) {
        _state.value = _state.value.copy(notice = null)
        val all = Voices.all(ctx)
        val want = voiceId?.takeIf { id -> all.any { it.id == id } } ?: all.firstOrNull()?.id ?: error("No voices installed")
        engine?.let { if (engineVoice == want) return@withContext it; if (it !== localEngine) it.close() }
        val v = all.first { it.id == want }
        if (v.isRemote) {
            engine = Voices.open(ctx, v); engineVoice = v.id
            return@withContext engine!!
        }
        val e = ensureLocal(v)
        engine = e; engineVoice = v.id
        e
    }

    /** The on-device engine (also the fallback when a voice server disappears). */
    private fun ensureLocal(pref: Voice? = null): TtsEngine {
        localEngine?.let { return it }
        _state.value = _state.value.copy(voiceLoading = true)
        val v = pref ?: Voices.local(ctx).let { l -> l.firstOrNull { it.id == voiceId } ?: l.first() }
        val e = Voices.open(ctx, v)
        localEngine = e
        _state.value = _state.value.copy(voiceLoading = false)
        return e
    }

    private fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
        val n = (x.size.toLong() * to / from).toInt()
        val out = FloatArray(n)
        val step = from.toDouble() / to
        for (i in 0 until n) {
            val p = i * step
            val j = p.toInt()
            val f = (p - j).toFloat()
            val a = x.getOrElse(j) { 0f }; val b = x.getOrElse(j + 1) { a }
            out[i] = a + (b - a) * f
        }
        return out
    }

    private fun newTrack(rate: Int): AudioTrack {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setBufferSizeInBytes(maxOf(min, rate / 4 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun releaseTrack() {
        val t = track ?: return
        track = null
        runCatching { t.pause(); t.flush(); t.release() }
    }

    // ------------------------------------------------------------------ audio focus

    private val am = ctx.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
            }
        }.build()

    private fun requestFocus() = am.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    private fun abandonFocus() { am.abandonAudioFocusRequest(focus) }

    @Suppress("unused") private fun intent() = Intent(ctx, ReaderService::class.java)
}
