package app.frontstv

import android.content.Context
import app.frontstv.net.FeedItem
import app.frontstv.net.json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * What has been watched/listened to on this TV: resume positions (Continue watching) and a
 * finished set (so overnight autoplay never repeats). Stored locally as JSON.
 */
class History(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("history", Context.MODE_PRIVATE)

    @Serializable
    data class Entry(val item: FeedItem, val positionMs: Long, val durationMs: Long, val updatedAt: Long, val finished: Boolean)

    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<Entry>> = _entries

    private fun load(): List<Entry> = runCatching {
        json.decodeFromString(ListSerializer(Entry.serializer()), prefs.getString("entries", "[]")!!)
    }.getOrDefault(emptyList())

    private fun save(list: List<Entry>) {
        val trimmed = list.sortedByDescending { it.updatedAt }.take(MAX)
        _entries.value = trimmed
        prefs.edit().putString("entries", json.encodeToString(ListSerializer(Entry.serializer()), trimmed)).apply()
    }

    @Synchronized
    fun progress(item: FeedItem, positionMs: Long, durationMs: Long) {
        val finished = durationMs > 0 && positionMs >= durationMs - FINISH_MARGIN_MS
        val e = Entry(item, if (finished) 0 else positionMs, durationMs, System.currentTimeMillis(), finished)
        save(_entries.value.filter { it.item.id != item.id } + e)
    }

    @Synchronized
    fun finished(item: FeedItem) {
        val prev = _entries.value.firstOrNull { it.item.id == item.id }
        save(_entries.value.filter { it.item.id != item.id } +
            Entry(item, 0, prev?.durationMs ?: 0, System.currentTimeMillis(), true))
    }

    fun resumeMs(id: String): Long = _entries.value.firstOrNull { it.item.id == id && !it.finished }?.positionMs ?: 0L

    fun isFinished(id: String) = _entries.value.any { it.item.id == id && it.finished }

    /** Started but not finished, most recent first (worth resuming: past the first 30 seconds). */
    fun inProgress(): List<Entry> = _entries.value.filter { !it.finished && it.positionMs > 30_000 }
        .sortedByDescending { it.updatedAt }

    companion object {
        private const val MAX = 400
        private const val FINISH_MARGIN_MS = 45_000L
    }
}
