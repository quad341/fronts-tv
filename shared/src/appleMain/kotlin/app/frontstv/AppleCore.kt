package app.frontstv

import app.frontstv.auth.Session
import app.frontstv.net.FrontsApi
import app.frontstv.net.Http
import app.frontstv.net.Site
import app.frontstv.tts.Doc
import app.frontstv.tts.Md

/**
 * Everything the Apple apps need, wired up with no-argument construction (Kotlin default
 * arguments aren't visible from Swift).
 */
class AppleCore {
    val http = Http(httpEngine(), "FrontsTV/0.1 (tvOS; unofficial)")
    val session = Session(UserDefaultsStore("fronts.auth."), http)
    val api = FrontsApi(http, session)
    val site = Site(api, http)
    val history = History(UserDefaultsStore("fronts.history."))

    @Throws(Exception::class)

    suspend fun feed(type: String?, channel: String?, cursor: String?) = api.feed(type, channel, null, cursor, 20)

    /** Article ready for reading aloud (title first, then paragraphs split into sentences). */
    @Throws(Exception::class)
    suspend fun article(item: app.frontstv.net.FeedItem): Doc? {
        val c = api.content(item.slug)
        val md = c.bodyMarkdown?.takeIf { it.isNotBlank() } ?: return null
        return Md.toDoc(item.id, c.title, c.byline ?: c.authorName, c.imageUrl ?: item.imageUrl, md, item)
    }

    /** Text to hand to a speech synthesizer for one utterance. */
    fun speakable(text: String) = Md.speakable(text)
}
