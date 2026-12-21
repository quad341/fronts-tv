package app.frontstv.net

import kotlinx.serialization.Serializable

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
    /** A URL a standard HLS/audio player can open directly, or null if the shape is unknown. */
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
