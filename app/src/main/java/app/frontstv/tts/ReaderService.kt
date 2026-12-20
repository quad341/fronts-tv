package app.frontstv.tts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import app.frontstv.FrontsApp
import app.frontstv.R
import app.frontstv.ui.MainActivity

/**
 * Keeps article reading alive when the app isn't in front, and exposes it as a MediaSession so
 * the remote's play/pause/stop/next/previous keys (and the system media controls) drive it.
 */
class ReaderService : Service() {

    private lateinit var session: MediaSession
    private val reader get() = FrontsApp.instance.reader

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, "FrontsReader").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = reader.resume()
                override fun onPause() = reader.pause()
                override fun onStop() = reader.stop()
                override fun onSkipToNext() = reader.nextParagraph()
                override fun onSkipToPrevious() = reader.prevParagraph()
                override fun onFastForward() = reader.nextParagraph()
                override fun onRewind() = reader.prevParagraph()
            })
            setSessionActivity(
                PendingIntent.getActivity(
                    this@ReaderService, 0, Intent(this@ReaderService, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            isActive = true
        }
        current = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        refresh()
        return START_NOT_STICKY
    }

    fun refresh() {
        val s = reader.state.value
        if (!s.active) { stopSelf(); return }
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, s.doc!!.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, s.doc.byline ?: "Fronts")
                .build()
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND
                )
                .setState(
                    if (s.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (s.playing) s.speed else 0f
                )
                .build()
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Reading aloud", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(s.doc.title)
            .setContentText(if (s.playing) "Reading aloud" else "Paused")
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken))
            .setOngoing(s.playing)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
    }

    override fun onDestroy() {
        current = null
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "reader"
        @Volatile private var current: ReaderService? = null

        fun start(ctx: Context) {
            runCatching { ctx.startForegroundService(Intent(ctx, ReaderService::class.java)) }
        }
        fun update(ctx: Context) { current?.let { s -> android.os.Handler(ctx.mainLooper).post { s.refresh() } } }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, ReaderService::class.java)) }
    }
}
