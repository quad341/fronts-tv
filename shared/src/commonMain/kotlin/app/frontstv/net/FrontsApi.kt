package app.frontstv.net

import app.frontstv.auth.Session

/** Fronts endpoints used by the TV apps. Auth comes from [Session]. */
class FrontsApi(private val http: Http, private val session: Session) {

    @Throws(Exception::class)

    suspend fun feed(
        type: String? = null,
        channel: String? = null,
        topic: String? = null,
        cursor: String? = null,
        limit: Int = 20,
    ): FeedPage {
        val q = buildList {
            type?.let { add("type" to it) }
            channel?.let { add("channel" to it) }
            topic?.let { add("topic" to it) }
            cursor?.let { add("cursor" to it) }
            add("limit" to limit.toString())
        }.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
        val r = http.get("$SITE/api/mobile/v1/feed?$q")
        if (r.code != 200) throw HttpException(r.code, r.body.take(200))
        return json.decodeFromString(r.body)
    }

    /** Full item, including the article body (bodyMarkdown) for members when signed in. */
    @Throws(Exception::class)
    suspend fun content(slug: String): Content {
        suspend fun once(force: Boolean): Http.Resp {
            val tok = if (session.signedIn) session.appToken(force) else null
            return http.get("$SITE/api/mobile/v1/content/$slug", tok?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap())
        }
        var r = once(false)
        if (r.code == 401 && session.signedIn) r = once(true)
        if (r.code != 200) throw HttpException(r.code, r.body.take(200))
        return json.decodeFromString(r.body)
    }

    /** Stream grant for a video or podcast. Needs the Firebase ID token (app tokens are refused). */
    @Throws(Exception::class)
    suspend fun playback(kind: String, id: String): Playback {
        suspend fun once(force: Boolean) = http.postJson(
            "$SITE/api/media/playback", """{"kind":${jstr(kind)},"id":${jstr(id)}}""",
            mapOf("Authorization" to "Bearer ${session.idToken(force)}"),
        )
        var r = once(false)
        if (r.code == 401) r = once(true)
        if (r.code != 200) throw HttpException(r.code, r.body.take(200))
        return json.decodeFromString(r.body)
    }

    companion object {
        fun encode(s: String): String = buildString {
            for (b in s.encodeToByteArray()) {
                val c = b.toInt() and 0xff
                if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code)
                    append(c.toChar())
                else append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
            }
        }
    }
}
