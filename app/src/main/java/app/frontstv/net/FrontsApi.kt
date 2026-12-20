package app.frontstv.net

import app.frontstv.auth.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

const val SITE = "https://fronts.co"

val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

class HttpException(val code: Int, message: String) : IOException("HTTP $code: $message")

/** Shared OkHttp client. Every request identifies as this app and as coming from fronts.co. */
val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .addInterceptor(Interceptor { chain ->
        val r = chain.request().newBuilder()
            .header("User-Agent", "FrontsTV/0.1 (Android TV; unofficial)")
            .header("Accept", "application/json")
        if (chain.request().url.host.endsWith("googleapis.com") || chain.request().url.host == "fronts.co") {
            r.header("Referer", "$SITE/").header("Origin", SITE)
        }
        chain.proceed(r.build())
    })
    .build()

private val JSON_TYPE = "application/json".toMediaType()

internal fun jsonBody(s: String) = s.toRequestBody(JSON_TYPE)

internal suspend fun call(req: Request): Pair<Int, String> = withContext(Dispatchers.IO) {
    http.newCall(req).execute().use { r: Response -> r.code to (r.body?.string() ?: "") }
}

@Serializable
data class FeedItem(
    val id: String,
    val type: String,
    val slug: String,
    val title: String,
    val excerpt: String? = null,
    val description: String? = null,
    val imageUrl: String? = null,
    val durationSeconds: Int? = null,
    val readingMinutes: Int? = null,
    val channel: String? = null,
    val topic: String? = null,
    val visibility: String? = null,
    val publishedAt: String? = null,
    val byline: String? = null,
    val authorName: String? = null,
    val url: String? = null,
)

@Serializable
data class FeedPage(val items: List<FeedItem> = emptyList(), val nextCursor: String? = null)

@Serializable
data class Content(
    val id: String,
    val type: String,
    val slug: String,
    val title: String,
    val excerpt: String? = null,
    val byline: String? = null,
    val authorName: String? = null,
    val publishedAt: String? = null,
    val imageUrl: String? = null,
    val readingMinutes: Int? = null,
    val durationSeconds: Int? = null,
    val bodyMarkdown: String? = null,
    val access: String? = null,
)

@Serializable
data class Playback(
    val contentId: String? = null,
    val delivery: String? = null,
    val playbackId: String? = null,
    val tokens: Map<String, String>? = null,
    val src: String? = null,
    val url: String? = null,
    val chapters: String? = null,
    val expires_at: Long? = null,
) {
    /** A URL ExoPlayer can open directly, or null if the response shape is unknown. */
    fun streamUrl(): String? = when {
        delivery == "mux" && playbackId != null -> {
            val t = tokens?.get("playback")
            "https://stream.mux.com/$playbackId.m3u8" + (if (t != null) "?token=$t" else "")
        }
        delivery == "hls" && src != null -> absolute(src)
        url != null -> absolute(url)
        else -> null
    }

    val isHls get() = delivery == "mux" || delivery == "hls"

    private fun absolute(u: String) = if (u.startsWith("http")) u else SITE + u
}

/** Fronts endpoints used by the TV app. Auth comes from [Session]. */
class FrontsApi(private val session: Session) {

    suspend fun feed(
        type: String? = null,
        channel: String? = null,
        topic: String? = null,
        cursor: String? = null,
        limit: Int = 20,
    ): FeedPage {
        val url = "$SITE/api/mobile/v1/feed".toHttpUrl().newBuilder().apply {
            type?.let { addQueryParameter("type", it) }
            channel?.let { addQueryParameter("channel", it) }
            topic?.let { addQueryParameter("topic", it) }
            cursor?.let { addQueryParameter("cursor", it) }
            addQueryParameter("limit", limit.toString())
        }.build()
        val (code, body) = call(Request.Builder().url(url).build())
        if (code != 200) throw HttpException(code, body.take(200))
        return json.decodeFromString(body)
    }

    /** Full article (bodyMarkdown) — needs the app token for members-only items. */
    suspend fun content(slug: String): Content {
        suspend fun once(force: Boolean): Pair<Int, String> {
            val tok = if (session.signedIn) session.appToken(force) else null
            val b = Request.Builder().url("$SITE/api/mobile/v1/content/$slug")
            tok?.let { b.header("Authorization", "Bearer $it") }
            return call(b.build())
        }
        var (code, body) = once(false)
        if (code == 401 && session.signedIn) { val r = once(true); code = r.first; body = r.second }
        if (code != 200) throw HttpException(code, body.take(200))
        return json.decodeFromString(body)
    }

    /** Stream grant for a video or podcast. Uses the Firebase ID token (app tokens are refused). */
    suspend fun playback(kind: String, id: String): Playback {
        suspend fun once(force: Boolean): Pair<Int, String> {
            val tok = session.idToken(force)
            return call(
                Request.Builder().url("$SITE/api/media/playback")
                    .header("Authorization", "Bearer $tok")
                    .post(jsonBody("""{"kind":${jstr(kind)},"id":${jstr(id)}}"""))
                    .build()
            )
        }
        var (code, body) = once(false)
        if (code == 401) { val r = once(true); code = r.first; body = r.second }
        if (code != 200) throw HttpException(code, body.take(200))
        return json.decodeFromString(body)
    }
}

internal fun jstr(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()
