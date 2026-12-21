package app.frontstv

import android.app.Application
import app.frontstv.auth.Session
import app.frontstv.net.FrontsApi
import app.frontstv.tts.Reader
import kotlinx.coroutines.launch

class FrontsApp : Application() {
    lateinit var session: Session; private set
    lateinit var api: FrontsApi; private set
    lateinit var site: app.frontstv.net.Site; private set
    val reader by lazy { Reader(this) }
    val history by lazy { History(PrefsStore(this, "history")) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        val http = app.frontstv.net.Http(userAgent = "FrontsTV/0.1 (Android TV; unofficial)")
        session = Session(PrefsStore(this, "auth"), http)
        api = FrontsApi(http, session)
        site = app.frontstv.net.Site(api, http)
        // Unpack the shared espeak phoneme data off the main thread so the first "Listen" is quick.
        app.frontstv.tts.Remote.start(this)
        reader.onFinished = ::readNextArticle
        kotlin.concurrent.thread(name = "voice-warmup") { runCatching { app.frontstv.tts.Voices.warmUp(this) } }
    }

    private val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

    /** Article autoplay: after a short pause, read the next unread article. */
    private fun readNextArticle(done: app.frontstv.tts.Doc) {
        val item = done.source ?: return
        history.finished(item)
        if (!getSharedPreferences("settings", MODE_PRIVATE).getBoolean("autoplay", true)) return
        appScope.launch {
            val next = runCatching { site.next(item) { id -> id == item.id || history.isFinished(id) } }.getOrNull()
                ?: history.oldestFinished(item.type) { id -> id == item.id }
                ?: return@launch
            val c = runCatching { api.content(next.slug) }.getOrNull() ?: return@launch
            val md = c.bodyMarkdown?.takeIf { it.isNotBlank() } ?: return@launch
            val doc = app.frontstv.tts.Md.toDoc(next.id, c.title, c.byline ?: c.authorName, c.imageUrl ?: next.imageUrl, md, next)
            kotlinx.coroutines.delay(2_500)
            // Only continue if nobody stopped or started something else meanwhile.
            val s = reader.state.value
            if (s.finished && s.doc?.id == done.id) reader.play(doc)
        }
    }

    companion object {
        lateinit var instance: FrontsApp; private set
    }
}
