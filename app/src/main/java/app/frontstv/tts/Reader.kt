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
    ) { val active get() = doc != null }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val synthCtx = newSingleThreadContext("tts-synth")
    private val audioCtx = newSingleThreadContext("tts-audio")

    @Volatile private var engine: TtsEngine? = null
    private var engineVoice: String? = null
    private var session: Job? = null
    @Volatile private var track: AudioTrack? = null

    private class Mark(val utterance: Int, val startFrame: Long, val frames: Long)
    private val marks = CopyOnWriteArrayList<Mark>()

    private val prefs = ctx.getSharedPreferences("reader", Context.MODE_PRIVATE)

    var voiceId: String?
        get() = prefs.getString("voice", null)
        set(v) { prefs.edit().putString("voice", v).apply(); scope.launch(synthCtx) { engine?.close(); engine = null } }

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
            val chunks = Channel<Chunk>(capacity = 3)
            val producer = launch(synthCtx) {
                for (i in from until doc.utterances.size) {
                    if (!isActive) break
                    val u = doc.utterances[i]
                    var pcm = eng.synth(Md.speakable(u.text), speed)
                    val pause = when {
                        doc.paras[u.para].kind == Para.Kind.TITLE -> 0.9f
                        u.endsPara -> 0.45f
                        else -> 0.08f
                    }
                    pcm = pcm.copyOf(pcm.size + (eng.sampleRate * pause / speed).toInt())
                    chunks.send(Chunk(i, pcm, eng.sampleRate))
                }
                chunks.close()
            }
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
                        marks += Mark(next.utterance, written, next.pcm.size.toLong())
                        if (_state.value.utterance != next.utterance && marks.size == 1) {
                            _state.value = _state.value.copy(utterance = next.utterance)
                        }
                        var off = 0
                        while (off < next.pcm.size && isActive) {
                            val n = t.write(next.pcm, off, next.pcm.size - off, AudioTrack.WRITE_BLOCKING)
                            if (n <= 0) break
                            off += n
                        }
                        written += next.pcm.size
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
                        }
                    }
                } finally {
                    producer.cancel()
                }
            }
        }
    }

    private suspend fun ensureEngine(): TtsEngine = withContext(synthCtx) {
        val want = voiceId ?: Voices.all(ctx).firstOrNull()?.id ?: error("No voices installed")
        engine?.let { if (engineVoice == want) return@withContext it; it.close() }
        _state.value = _state.value.copy(voiceLoading = true)
        val v = Voices.all(ctx).firstOrNull { it.id == want } ?: Voices.all(ctx).first()
        val e = Voices.open(ctx, v)
        engine = e; engineVoice = v.id
        _state.value = _state.value.copy(voiceLoading = false)
        e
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
