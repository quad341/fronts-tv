package app.frontstv.player

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView
import app.frontstv.FrontsApp
import app.frontstv.auth.Session
import app.frontstv.net.FeedItem
import app.frontstv.net.HttpException
import coil.load
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plays Fronts videos and podcasts, one after another: when an item ends, the next part of its
 * series (or the site's "up next" pick) starts after a short countdown. OK plays it right away;
 * Back always leaves the player.
 */
class PlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private lateinit var view: PlayerView
    private lateinit var status: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var audioArt: ImageView
    private lateinit var audioBg: ImageView
    private lateinit var audioTitle: TextView
    private lateinit var audioBox: View
    private lateinit var upNext: LinearLayout
    private lateinit var upNextTitle: TextView
    private lateinit var upNextCount: TextView
    private lateinit var upNextArt: ImageView
    private val history get() = FrontsApp.instance.history
    private var progressJob: Job? = null
    private var grantExpires: Long? = null // stream token expiry (epoch ms)
    private lateinit var night: FrameLayout
    private lateinit var nightText: TextView
    private val nightHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val enterNight = Runnable { setNight(true) }
    private val driftNight = object : Runnable {
        override fun run() {
            if (night.visibility != View.VISIBLE) return
            val w = (night.width - nightText.width).coerceAtLeast(1)
            val h = (night.height - nightText.height).coerceAtLeast(1)
            nightText.animate().x((Math.random() * w).toFloat()).y((Math.random() * h).toFloat()).setDuration(4_000).start()
            nightHandler.postDelayed(this, 45_000)
        }
    }

    private lateinit var cur: FeedItem
    private val seen = mutableSetOf<String>()
    private var next: FeedItem? = null
    private var nextJob: Job? = null
    private var countdown: Job? = null
    private val isAudio get() = cur.type == "podcast"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FrontsApp.instance.reader.pause() // reading aloud and watching don't mix
        cur = intent.getStringExtra(EXTRA_ITEM)?.let { runCatching { app.frontstv.net.json.decodeFromString(FeedItem.serializer(), it) }.getOrNull() } ?: FeedItem(
            id = intent.getStringExtra(EXTRA_ID)!!, type = intent.getStringExtra(EXTRA_KIND) ?: "video",
            slug = intent.getStringExtra(EXTRA_SLUG) ?: "", title = intent.getStringExtra(EXTRA_TITLE) ?: "",
            imageUrl = intent.getStringExtra(EXTRA_IMAGE),
        )
        buildViews()
        play(cur)
    }

    // ------------------------------------------------------------------ playback

    private fun play(item: FeedItem, resumeAt: Long? = null, startPlaying: Boolean = true) {
        cur = item
        seen += item.id
        next = null
        nextJob?.cancel()
        hideUpNext()
        status.visibility = View.GONE
        spinner.visibility = View.VISIBLE
        showAudioChrome()
        bumpIdle()
        lifecycleScope.launch {
            try {
                val pb = FrontsApp.instance.api.playback(item.type, item.id)
                grantExpires = pb.expires_at?.times(1000)
                val url = pb.streamUrl() ?: throw IllegalStateException("Unknown stream format")
                val p = player ?: newPlayer()
                val mi = MediaItem.Builder().setUri(url).setMediaId(item.id)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).build())
                if (pb.isHls) mi.setMimeType(MimeTypes.APPLICATION_M3U8)
                p.setMediaItem(mi.build())
                if (resumeAt != null) p.seekTo(resumeAt)
                else history.resumeMs(item.id).takeIf { it > 15_000 }?.let { p.seekTo(it - 5_000) }
                p.prepare()
                p.playWhenReady = startPlaying
                findNextInBackground()
                trackProgress()
                if (retryFor == item.id) status.visibility = View.GONE
                if (night.visibility == View.VISIBLE) nightText.text = nightLabel()
            } catch (e: Session.NotSignedIn) {
                fail("Sign in to watch. Press Back, then open Account.")
            } catch (e: HttpException) {
                if (e.code == 403) fail("This needs Fronts Insider.") else recover("Couldn't start playback (${e.code}).")
            } catch (t: Throwable) {
                recover("Couldn't start playback: ${t.message}")
            }
        }
    }

    private fun newPlayer(): ExoPlayer {
        // A TV on a decent network should get the top rendition immediately, not ramp up from 240p.
        val selector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this).apply {
            setParameters(buildUponParameters().setForceHighestSupportedBitrate(true))
        }
        val p = ExoPlayer.Builder(this)
            .setTrackSelector(selector)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .setHandleAudioBecomingNoisy(true)
            .build()
        p.setAudioAttributes(
            androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                spinner.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                updateKeepScreenOn()
                if (state == Player.STATE_ENDED) {
                    history.finished(cur)
                    onEnded()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateKeepScreenOn()
                if (isPlaying && isAudio) bumpIdle()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updateKeepScreenOn()
            override fun onPlayerError(error: PlaybackException) = recover("Playback error: ${error.errorCodeName}")
        })
        player = p
        mediaSession = MediaSession.Builder(this, p).setId("fronts-player").build()
        view.player = p
        return p
    }

    /** Work out what comes next while this one plays, so the hand-off is instant. */
    private fun findNextInBackground() {
        val item = cur
        nextJob = lifecycleScope.launch {
            delay(8_000) // let the current stream get going first
            next = FrontsApp.instance.site.nextFor(item, history, seen.toSet())
            android.util.Log.i("FrontsPlayer", "next after ${item.slug}: ${next?.slug}")
        }
    }

    /** Save the position every 15 s so Continue watching (and a power cut at 3am) lose little. */
    private fun trackProgress() {
        progressJob?.cancel()
        val item = cur
        progressJob = lifecycleScope.launch {
            while (isActive) {
                delay(15_000)
                val p = player ?: break
                if (p.duration > 0 && p.isPlaying) history.progress(item, p.currentPosition, p.duration)
                // Stream tokens last ~4h; renew 10 min early so a long pause or stall never hits expiry.
                val exp = grantExpires
                if (exp != null && exp - System.currentTimeMillis() < 10 * 60_000L) {
                    if (p.duration > 0) history.progress(item, p.currentPosition, p.duration)
                    play(item, resumeAt = p.currentPosition, startPlaying = p.playWhenReady)
                    break
                }
            }
        }
    }

    private fun onEnded() {
        lifecycleScope.launch {
            nextJob?.join()
            val n = next
            if (n == null || !autoplay) { setNight(false); finish(); return@launch }
            showUpNext(n)
        }
    }

    private val autoplay get() = getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("autoplay", true)

    // ------------------------------------------------------------------ up next card

    private fun showUpNext(n: FeedItem) {
        upNextTitle.text = n.title
        n.imageUrl?.let { upNextArt.load(it) }
        upNext.visibility = View.VISIBLE
        updateKeepScreenOn()
        // The card replaces the controls; don't let them pop back up over it.
        view.useController = false
        countdown?.cancel()
        countdown = lifecycleScope.launch {
            for (s in UP_NEXT_SECONDS downTo 1) {
                upNextCount.text = "Playing in $s s  ·  OK to play now  ·  Back to stop"
                delay(1_000)
            }
            if (isActive) play(n)
        }
    }

    private fun hideUpNext() {
        countdown?.cancel(); countdown = null
        if (::upNext.isInitialized) upNext.visibility = View.GONE
        if (::view.isInitialized) view.useController = true
        updateKeepScreenOn()
    }

    // ------------------------------------------------------------------ keys

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        when (event.keyCode) {
            // Back always bails out of the player, whatever is on screen.
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_MEDIA_STOP -> {
                if (event.action == KeyEvent.ACTION_UP) finish()
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN) bumpIdle()
        if (night.visibility == View.VISIBLE) {
            // Any key (other than Back, handled above) just wakes the screen.
            if (event.action == KeyEvent.ACTION_UP) setNight(false)
            return true
        }
        if (upNext.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_UP && event.keyCode in OK_KEYS) next?.let { play(it) }
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_MEDIA_NEXT && event.action == KeyEvent.ACTION_UP) {
            next?.let { play(it) }; return true
        }
        val p = player
        if (p != null) when (event.keyCode) {
            // Left/right always scrub, like every TV player; holding repeats.
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (event.action == KeyEvent.ACTION_DOWN) { p.seekBack(); view.showController() }
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (event.action == KeyEvent.ACTION_DOWN) { p.seekForward(); view.showController() }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (!view.isControllerFullyVisible) {
                // OK with no controls showing = play/pause
                if (event.action == KeyEvent.ACTION_UP) { p.playWhenReady = !p.playWhenReady; view.showController() }
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && !view.isControllerFullyVisible && event.keyCode in DPAD) {
            view.showController(); return true
        }
        return view.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onStop() {
        super.onStop()
        hideUpNext()
        nightHandler.removeCallbacksAndMessages(null)
        player?.let { p ->
            if (p.duration > 0) history.progress(cur, p.currentPosition, p.duration)
            p.pause()
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        updateKeepScreenOn()
        bumpIdle()
    }

    /** Keep the TV awake only while actively playing (or buffering / counting down); paused lets the TV screensaver run. */
    private fun updateKeepScreenOn() {
        val p = player
        val keepOn = p?.isPlaying == true ||
            (p?.playbackState == Player.STATE_BUFFERING && p.playWhenReady) ||
            (::upNext.isInitialized && upNext.visibility == View.VISIBLE)
        if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ------------------------------------------------------------------ night screen

    /** For audio-only playback (podcasts), fade the picture to black after a few idle minutes (OLED-safe). */
    private fun bumpIdle() {
        nightHandler.removeCallbacks(enterNight)
        if (isAudio) nightHandler.postDelayed(enterNight, NIGHT_AFTER_MS)
        else if (::night.isInitialized) setNight(false)
    }

    private fun nightLabel() = "Fronts.co  ·  ${cur.title}"

    private fun setNight(on: Boolean) {
        if (on == (night.visibility == View.VISIBLE)) return
        if (on) {
            if (!isAudio) return
            if (player?.isPlaying != true && upNext.visibility != View.VISIBLE) { bumpIdle(); return }
            view.hideController()
            nightText.text = nightLabel()
            night.alpha = 0f
            night.visibility = View.VISIBLE
            night.animate().alpha(1f).setDuration(3_000).start()
            nightHandler.postDelayed(driftNight, 1_000)
        } else {
            night.animate().cancel()
            night.visibility = View.GONE
            nightHandler.removeCallbacks(driftNight)
            bumpIdle()
        }
    }

    override fun onDestroy() {
        mediaSession?.release()
        player?.release()
        player = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ views

    /**
     * Overnight-proof error handling: retry the same item from where it was (network blips,
     * expired stream tokens), and after a few failures move on to the next item instead of stopping.
     */
    private var retries = 0
    private var retryFor: String? = null
    private fun recover(msg: String) {
        if (retryFor != cur.id) { retryFor = cur.id; retries = 0 }
        retries++
        val pos = player?.currentPosition ?: 0L
        if (pos > 0 && player?.duration ?: 0 > 0) history.progress(cur, pos, player!!.duration)
        lifecycleScope.launch {
            if (retries <= 4) {
                status.text = "Connection trouble, retrying…"; status.visibility = View.VISIBLE
                delay(5_000L * retries)
                play(cur)
            } else {
                val n = next ?: FrontsApp.instance.site.nextFor(cur, history, seen.toSet())
                if (n != null && autoplay) play(n) else fail(msg)
            }
        }
    }

    private fun fail(msg: String) {
        spinner.visibility = View.GONE
        status.text = "$msg\n\nPress Back to return."
        status.visibility = View.VISIBLE
        updateKeepScreenOn()
    }

    private fun showAudioChrome() {
        audioBox.visibility = if (isAudio) View.VISIBLE else View.GONE
        audioBg.visibility = audioBox.visibility
        view.controllerShowTimeoutMs = if (isAudio) 0 else 4_000
        if (isAudio) {
            audioTitle.text = cur.title
            cur.imageUrl?.let { audioArt.load(it); audioBg.load(it) }
        }
    }

    private fun buildViews() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        audioBg = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0.3f }
        root.addView(audioBg, FrameLayout.LayoutParams(-1, -1))
        audioArt = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        audioTitle = TextView(this).apply {
            textSize = 22f; setTextColor(Color.WHITE); typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER; setPadding(dp(64), dp(18), dp(64), 0)
        }
        audioBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(audioArt, LinearLayout.LayoutParams(dp(400), dp(225)))
            addView(audioTitle)
        }
        root.addView(audioBox, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = dp(100) })

        view = PlayerView(this).apply {
            useController = true
            setShowSubtitleButton(true)
            setShowNextButton(false); setShowPreviousButton(false)
            controllerAutoShow = true
            setShutterBackgroundColor(Color.TRANSPARENT)
        }
        root.addView(view, FrameLayout.LayoutParams(-1, -1))

        spinner = ProgressBar(this).apply { isIndeterminate = true }
        root.addView(spinner, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        status = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
            setPadding(dp(64), 0, dp(64), 0); visibility = View.GONE
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        // "Up next" card, bottom-right.
        upNextArt = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        upNextTitle = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 17f; typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            maxLines = 2; setPadding(0, dp(10), 0, dp(4))
        }
        upNextCount = TextView(this).apply { setTextColor(0xFFD9B36C.toInt()); textSize = 12f }
        upNext = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(0xE6161B22.toInt()); cornerRadius = dp(12).toFloat() }
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(TextView(this@PlayerActivity).apply {
                text = "UP NEXT"; setTextColor(0xFF9DA3AB.toInt()); textSize = 11f; letterSpacing = 0.15f
                setPadding(0, 0, 0, dp(8))
            })
            addView(upNextArt, LinearLayout.LayoutParams(dp(288), dp(162)))
            addView(upNextTitle, LinearLayout.LayoutParams(dp(288), -2))
            addView(upNextCount)
            visibility = View.GONE
        }
        root.addView(upNext, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(40); bottomMargin = dp(40)
        })
        night = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
        nightText = TextView(this).apply { setTextColor(0x55FFFFFF); textSize = 13f; maxLines = 1 }
        night.addView(nightText, FrameLayout.LayoutParams(-2, -2))
        root.addView(night, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_KIND = "kind"
        const val EXTRA_SLUG = "slug"
        const val EXTRA_TITLE = "title"
        const val EXTRA_IMAGE = "image"
        const val EXTRA_ITEM = "item"
        private const val UP_NEXT_SECONDS = 10
        private const val NIGHT_AFTER_MS = 4 * 60_000L
        private val DPAD = setOf(
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_ENTER,
        )
        private val OK_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)

        fun intent(ctx: Context, item: FeedItem) =
            Intent(ctx, PlayerActivity::class.java)
                .putExtra(EXTRA_ID, item.id).putExtra(EXTRA_KIND, item.type).putExtra(EXTRA_SLUG, item.slug)
                .putExtra(EXTRA_TITLE, item.title).putExtra(EXTRA_IMAGE, item.imageUrl)
                .putExtra(EXTRA_ITEM, app.frontstv.net.json.encodeToString(FeedItem.serializer(), item))
    }
}
