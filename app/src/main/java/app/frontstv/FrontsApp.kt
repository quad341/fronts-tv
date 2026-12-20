package app.frontstv

import android.app.Application
import app.frontstv.auth.Session
import app.frontstv.net.FrontsApi
import app.frontstv.tts.Reader

class FrontsApp : Application() {
    lateinit var session: Session; private set
    lateinit var api: FrontsApi; private set
    lateinit var site: app.frontstv.net.Site; private set
    val reader by lazy { Reader(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = Session(this)
        api = FrontsApi(session)
        site = app.frontstv.net.Site(api)
        // Unpack the shared espeak phoneme data off the main thread so the first "Listen" is quick.
        app.frontstv.tts.Remote.start(this)
        kotlin.concurrent.thread(name = "voice-warmup") { runCatching { app.frontstv.tts.Voices.warmUp(this) } }
    }

    companion object {
        lateinit var instance: FrontsApp; private set
    }
}
