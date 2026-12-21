package app.frontstv.net

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Bits of fronts.co that the mobile API doesn't expose (yet): the homepage's featured item,
 * series (ordered parts) and each video's "up next" list. Read from the public HTML.
 */
class Site(private val api: FrontsApi, private val http: Http) {

    data class Featured(
        val title: String,
        val description: String?,
        val imageUrl: String?,
        val watch: FeedItem?,      // the item the "Watch now" button plays
        val seriesPath: String?,   // "All parts"
    )

    data class Series(val title: String, val path: String, val parts: List<FeedItem>)

    private val itemCache = HashMap<String, FeedItem>()
    private val seriesCache = HashMap<String, Series>()
    private val lock = Mutex()

    private suspend fun page(path: String): String {
        val r = http.get(SITE + path, mapOf("Accept" to "text/html"))
        if (r.code != 200) throw HttpException(r.code, path)
        return r.body
    }

    /** "/videos/<slug>/" (or a full URL) -> a playable feed item, via the mobile content endpoint. */
    @Throws(Exception::class)
    suspend fun item(pathOrUrl: String): FeedItem? {
        val path = pathOrUrl.removePrefix(SITE)
        val m = Regex("""^/(videos?|podcasts?|article)/([a-z0-9-]+)/?""").find(path) ?: return null
        val slug = m.groupValues[2]
        if (slug in NOT_ITEMS) return null
        lock.withLock { itemCache[slug] }?.let { return it }
        val c = runCatching { api.content(slug) }.getOrNull() ?: return null
        val it = FeedItem(
            id = c.id, type = c.type, slug = c.slug, title = c.title, excerpt = c.excerpt,
            imageUrl = c.imageUrl, durationSeconds = c.durationSeconds, readingMinutes = c.readingMinutes,
            publishedAt = c.publishedAt, byline = c.byline,
        )
        lock.withLock { itemCache[slug] = it }
        return it
    }

    @Throws(Exception::class)

    suspend fun featured(): Featured? {
        val h = page("/")
        val start = h.indexOf("data-editorial-feature").takeIf { it >= 0 } ?: return null
        val tagStart = h.lastIndexOf('<', start)
        val end = h.indexOf("</section>", start).takeIf { it > 0 } ?: (start + 8000)
        val sec = h.substring(tagStart, end)
        val title = attr(sec, "aria-label") ?: text(Regex("""<h[12][^>]*>(.*?)</h[12]>""", RegexOption.DOT_MATCHES_ALL).find(sec)?.groupValues?.get(1))
            ?: return null
        val desc = Regex("""</h[12]>\s*<p[^>]*>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL).find(sec)?.groupValues?.get(1)?.let(::text)
        val img = Regex("""src="([^"]*cms-images[^"]+)"""").find(sec)?.groupValues?.get(1)
            ?.replace(Regex("""width=\d+,height=\d+"""), "width=1600,height=900")
        val watchPath = Regex("""href="(/(?:videos|podcast|article)/[^"#?]+)"""").find(sec)?.groupValues?.get(1)
        val seriesPath = Regex("""href="(/series/[^"#?]+)"""").find(sec)?.groupValues?.get(1)
        return Featured(title, desc, img, watchPath?.let { item(it) }, seriesPath)
    }

    /** Ordered parts of a series page (/series/<group>/<slug>/), from its schema.org ItemList. */
    @Throws(Exception::class)
    suspend fun series(path: String): Series? {
        lock.withLock { seriesCache[path] }?.let { return it }
        val h = page(path)
        var name: String? = null
        val urls = mutableListOf<String>()
        for (m in Regex("""<script type="application/ld\+json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).findAll(h)) {
            val o = runCatching { json.parseToJsonElement(m.groupValues[1]).jsonObject }.getOrNull() ?: continue
            val list = (o["mainEntity"] as? JsonObject)?.get("itemListElement") as? JsonArray
                ?: o["itemListElement"] as? JsonArray ?: continue
            if (o["@type"]?.jsonPrimitive?.content == "BreadcrumbList") continue
            name = o["name"]?.jsonPrimitive?.content ?: name
            list.sortedBy { it.jsonObject["position"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0 }
                .mapNotNullTo(urls) { it.jsonObject["url"]?.jsonPrimitive?.content }
        }
        if (urls.isEmpty()) return null
        val parts = coroutineScope { urls.map { async { item(it) } }.awaitAll().filterNotNull() }
        val s = Series(name ?: "Series", path, parts)
        lock.withLock { seriesCache[path] = s }
        return s
    }

    /** All multi-part series listed on /series/ (shows like Briefing Room aren't ordered, so skipped). */
    @Throws(Exception::class)
    suspend fun allSeries(): List<Series> {
        val h = runCatching { page("/series/") }.getOrNull() ?: return emptyList()
        val paths = Regex("""href="(/series/[a-z0-9-]+/[a-z0-9-]+/)"""").findAll(h).map { it.groupValues[1] }.distinct().toList()
        return coroutineScope { paths.map { async { runCatching { series(it) }.getOrNull() } }.awaitAll().filterNotNull() }
    }

    /**
     * What should play after [item]: the next part if it belongs to a series, otherwise the
     * first of the site's own "up next" picks for that video.
     */
    @Throws(Exception::class)
    suspend fun next(item: FeedItem, skip: (String) -> Boolean = { false }): FeedItem? {
        for (s in allSeries()) {
            val i = s.parts.indexOfFirst { it.slug == item.slug }
            if (i >= 0) s.parts.drop(i + 1).firstOrNull { !skip(it.id) }?.let { return it }
        }
        if (item.type == "video") upNext(item, skip)?.let { return it }
        // Never run dry: the newest item of the same kind that hasn't been played yet.
        var cursor: String? = null
        repeat(6) {
            val page = runCatching { api.feed(type = item.type, cursor = cursor, limit = 50) }.getOrNull() ?: return null
            page.items.firstOrNull { it.id != item.id && !skip(it.id) }?.let { return it }
            cursor = page.nextCursor ?: return null
        }
        return null
    }

    /**
     * The whole autoplay policy: next series part, the site's up-next, the newest unplayed item,
     * and when nothing new is left, a rerun of what was watched longest ago. Never repeats
     * anything in [sessionSeen] (what this session already played).
     */
    @Throws(Exception::class)
    suspend fun nextFor(item: FeedItem, history: app.frontstv.History, sessionSeen: Set<String>): FeedItem? =
        runCatching { next(item) { id -> id == item.id || id in sessionSeen || history.isFinished(id) } }.getOrNull()
            ?: history.oldestFinished(item.type) { id -> id == item.id || id in sessionSeen }

    private suspend fun upNext(item: FeedItem, skip: (String) -> Boolean): FeedItem? {
        val h = runCatching { page("/videos/${item.slug}/") }.getOrNull() ?: return null
        val raw = attr(h, "data-video-up-next") ?: return null
        val arr = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return null
        for (e in arr) {
            val path = e.jsonObject["path"]?.jsonPrimitive?.content ?: continue
            val it = item(path) ?: continue
            if (it.id != item.id && !skip(it.id)) return it
        }
        return null
    }

    private fun attr(html: String, name: String): String? =
        Regex("""$name="([^"]*)"""").find(html)?.groupValues?.get(1)?.let { decode(it) }

    private fun text(s: String?): String? = s?.let { decode(it.replace(Regex("<[^>]+>"), "")).trim() }?.takeIf { it.isNotEmpty() }

    private fun decode(s: String): String = Regex("""&(#x[0-9a-fA-F]+|#\d+|amp|quot|apos|lt|gt|nbsp);""").replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"; "quot" -> "\""; "apos" -> "'"; "lt" -> "<"; "gt" -> ">"; "nbsp" -> " "
            else -> (if (e.startsWith("#x")) e.substring(2).toInt(16) else e.substring(1).toInt()).let { cp ->
                if (cp < 0x10000) cp.toChar().toString()
                else charArrayOf(((cp - 0x10000) shr 10 or 0xD800).toChar(), ((cp - 0x10000) and 0x3FF or 0xDC00).toChar()).concatToString()
            }
        }
    }

    companion object {
        private val NOT_ITEMS = setOf("exclusives", "warfronts", "homefronts", "defensefronts")
    }
}
