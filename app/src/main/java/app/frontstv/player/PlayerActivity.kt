package app.frontstv.player

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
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
import app.frontstv.net.HttpException
import coil.load
import kotlinx.coroutines.launch

/**
 * Plays a Fronts video (Mux HLS) or podcast. Back always leaves immediately; the remote's media
 * keys and D-pad work as usual (left/right seek 10s/30s, center shows controls / toggles play).
 */
class PlayerActivity : ComponentActivity() {

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private lateinit var view: PlayerView
    private lateinit var status: TextView
    private lateinit var spinner: ProgressBar
    private val prefs by lazy { getSharedPreferences("positions", Context.MODE_PRIVATE) }

    private val id by lazy { intent.getStringExtra(EXTRA_ID)!! }
    private val kind by lazy { intent.getStringExtra(EXTRA_KIND) ?: "video" }
    private val title by lazy { intent.getStringExtra(EXTRA_TITLE) ?: "" }
    private val image by lazy { intent.getStringExtra(EXTRA_IMAGE) }
    private val isAudio get() = kind == "podcast"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Reading aloud and watching don't mix.
        FrontsApp.instance.reader.pause()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        if (isAudio) {
            root.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = 0.35f
                image?.let { load(it) }
            }, FrameLayout.LayoutParams(-1, -1))
            root.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(ImageView(this@PlayerActivity).apply {
                    image?.let { load(it) }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }, LinearLayout.LayoutParams(dp(480), dp(270)))
                addView(TextView(this@PlayerActivity).apply {
                    text = title; textSize = 26f; setTextColor(Color.WHITE)
                    typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    gravity = Gravity.CENTER; setPadding(dp(80), dp(24), dp(80), 0)
                })
            }, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = dp(120) })
        }
        view = PlayerView(this).apply {
            useController = true
            setShowSubtitleButton(true)
            setShowNextButton(false); setShowPreviousButton(false)
            controllerAutoShow = true
            if (isAudio) { controllerShowTimeoutMs = 0; controllerHideOnTouch = false; setShutterBackgroundColor(Color.TRANSPARENT) }
        }
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        spinner = ProgressBar(this).apply { isIndeterminate = true }
        root.addView(spinner, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        status = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER
            setPadding(dp(80), 0, dp(80), 0); visibility = View.GONE
        }
        root.addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        setContentView(root)
        start()
    }

    private fun start() {
        lifecycleScope.launch {
            try {
                val pb = FrontsApp.instance.api.playback(kind, id)
                val url = pb.streamUrl() ?: throw IllegalStateException("Unknown stream format")
                val p = ExoPlayer.Builder(this@PlayerActivity)
                    .setSeekBackIncrementMs(10_000)
                    .setSeekForwardIncrementMs(30_000)
                    .setHandleAudioBecomingNoisy(true)
                    .build()
                player = p
                p.setAudioAttributes(
                    androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(if (isAudio) C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    true,
                )
                mediaSession = MediaSession.Builder(this@PlayerActivity, p).setId("fronts-$id").build()
                view.player = p
                val item = MediaItem.Builder().setUri(url).setMediaId(id)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                if (pb.isHls) item.setMimeType(MimeTypes.APPLICATION_M3U8)
                p.setMediaItem(item.build())
                prefs.getLong(id, 0L).takeIf { it > 15_000 }?.let { p.seekTo(it - 5_000) }
                p.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        spinner.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                        if (state == Player.STATE_ENDED) { prefs.edit().remove(id).apply(); finish() }
                    }
                    override fun onPlayerError(error: PlaybackException) = fail("Playback error: ${error.errorCodeName}")
                })
                p.prepare()
                p.playWhenReady = true
            } catch (e: Session.NotSignedIn) {
                fail("Sign in to watch. Press Back, then open Account.")
            } catch (e: HttpException) {
                fail(if (e.code == 403) "This needs Fronts Insider." else "Couldn't start playback (${e.code}).")
            } catch (t: Throwable) {
                fail("Couldn't start playback: ${t.message}")
            }
        }
    }

    private fun fail(msg: String) {
        spinner.visibility = View.GONE
        status.text = "$msg\n\nPress Back to return."
        status.visibility = View.VISIBLE
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        when (event.keyCode) {
            // Back always bails out of the player, controls visible or not.
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                if (event.action == KeyEvent.ACTION_UP) finish()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> {
                if (event.action == KeyEvent.ACTION_UP) finish()
                return true
            }
        }
        // Any D-pad press reveals the controls; PlayerView handles the rest.
        if (event.action == KeyEvent.ACTION_DOWN && !view.isControllerFullyVisible && event.keyCode in DPAD) {
            view.showController(); return true
        }
        return view.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        player?.let { p ->
            val pos = p.currentPosition
            val dur = p.duration
            if (dur > 0 && pos < dur - 30_000) prefs.edit().putLong(id, pos).apply()
            else prefs.edit().remove(id).apply()
            p.pause()
        }
    }

    override fun onDestroy() {
        mediaSession?.release()
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_KIND = "kind"
        const val EXTRA_TITLE = "title"
        const val EXTRA_IMAGE = "image"
        private val DPAD = setOf(
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_ENTER,
        )

        fun intent(ctx: Context, id: String, kind: String, title: String, image: String?) =
            Intent(ctx, PlayerActivity::class.java)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_KIND, kind)
                .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_IMAGE, image)
    }
}
