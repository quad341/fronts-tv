package app.frontstv

import app.frontstv.auth.Session
import app.frontstv.auth.Sha256
import app.frontstv.net.FrontsApi
import app.frontstv.net.Http
import app.frontstv.net.Playback
import app.frontstv.net.Site
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SharedTest {
    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    @Test fun sha256Vectors() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hex(Sha256.digest(ByteArray(0))))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex(Sha256.digest("abc".encodeToByteArray())))
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            hex(Sha256.digest("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()))
        )
    }

    @Test fun pkceChallengeMatchesRfc7636Example() {
        // RFC 7636 appendix B
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Session.b64u(Sha256.digest(verifier.encodeToByteArray())))
    }

    @Test fun oobCodeFromLinks() {
        val code = "QpgHhAD6O7umbO3KBfouNWzlKwtNQqSebGsoSfO9nmsAAAGilZ2VPA"
        assertEquals(code, Session.extractOobCode("https://fronts.co/login/?mode=signIn&oobCode=$code"))
        assertEquals(code, Session.extractOobCode("https://tracker.example/x?u=https%3A%2F%2Ffronts.co%2Flogin%2F%3FoobCode%3D$code"))
        assertEquals(code, Session.extractOobCode("  $code \n"))
        assertNull(Session.extractOobCode("hello"))
    }

    @Test fun streamUrls() {
        assertEquals("https://stream.mux.com/abc.m3u8?token=t", Playback(delivery = "mux", playbackId = "abc", tokens = mapOf("playback" to "t")).streamUrl())
        assertEquals("https://fronts.co/api/media/audio/x?grant=1", Playback(url = "/api/media/audio/x?grant=1").streamUrl())
    }

    @Test fun queryEncoding() {
        assertEquals("%7B%22publishedAt%22%3A1%7D", FrontsApi.encode("{\"publishedAt\":1}"))
    }

    @Test fun featuredSeriesAndNextFromSitePages() = runTest {
        val home = """<html><section data-editorial-feature aria-label="The Complete History of China &amp; Taiwan" class="x">
            <h1>The Complete History</h1><p>The Taiwan Strait is one of the most dangerous flashpoints.</p>
            <img src="https://fronts.co/cdn-cgi/image/width=1200,height=675,fit=cover/cms-images/p3.jpg">
            <a href="/videos/history-part-three/">Watch now</a><a href="/series/documentaries/history/">All parts</a></section></html>"""
        val series = """<script type="application/ld+json">{"@type":"CollectionPage","name":"History","mainEntity":{"@type":"ItemList","itemListElement":[
            {"@type":"ListItem","position":2,"url":"https://fronts.co/videos/history-part-two/"},
            {"@type":"ListItem","position":1,"url":"https://fronts.co/videos/history-part-one/"}]}}</script>"""
        val seriesIndex = """<a href="/series/documentaries/history/">History</a>"""
        fun content(slug: String) = """{"id":"id-$slug","type":"video","slug":"$slug","title":"T $slug"}"""
        val engine = MockEngine { req ->
            val path = req.url.encodedPath
            val body = when {
                path == "/" -> home
                path == "/series/" -> seriesIndex
                path.startsWith("/series/") -> series
                path.startsWith("/api/mobile/v1/content/") -> content(path.substringAfterLast('/'))
                else -> return@MockEngine respond("", HttpStatusCode.NotFound)
            }
            respond(body, HttpStatusCode.OK, headersOf("Content-Type", "text/html"))
        }
        val http = Http(engine)
        val api = FrontsApi(http, Session(MemoryStore(), http))
        val site = Site(api, http)

        val f = assertNotNull(site.featured())
        assertEquals("The Complete History of China & Taiwan", f.title)
        assertEquals("history-part-three", f.watch?.slug)
        assertEquals("/series/documentaries/history/", f.seriesPath)
        assertEquals(true, f.imageUrl?.contains("width=1600,height=900"))

        val s = assertNotNull(site.series("/series/documentaries/history/"))
        assertEquals(listOf("history-part-one", "history-part-two"), s.parts.map { it.slug }) // ordered by position

        val next = site.next(s.parts[0])
        assertEquals("history-part-two", next?.slug)
    }
}
