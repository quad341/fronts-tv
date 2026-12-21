package app.frontstv

import app.frontstv.net.FeedItem
import app.frontstv.net.json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/**
 * What has been watched/listened to on this TV: resume positions (Continue watching) and a
 * finished set (so overnight autoplay never repeats). Stored locally as JSON.
 */
class History(private val store: KeyValueStore) {

    @Serializable
    data class Entry(val item: FeedItem, val positionMs: Long, val durationMs: Long, val updatedAt: Long, val finished: Boolean)

    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<Entry>> = _entries

    private fun load(): List<Entry> = runCatching {
        json.decodeFromString(ListSerializer(Entry.serializer()), store.getString("entries") ?: "[]")
    }.getOrDefault(emptyList())

    /** Atomic read-modify-write (callers may be on different threads), then persist. */
    private fun mutate(f: (List<Entry>) -> List<Entry>) {
        val trimmed = _entries.updateAndGet { f(it).sortedByDescending { e -> e.updatedAt }.take(MAX) }
        store.putString("entries", json.encodeToString(ListSerializer(Entry.serializer()), trimmed))
    }

    fun progress(item: FeedItem, positionMs: Long, durationMs: Long) {
        val finished = durationMs > 0 && positionMs >= durationMs - FINISH_MARGIN_MS
        val e = Entry(item, if (finished) 0 else positionMs, durationMs, nowMillis(), finished)
        mutate { list -> list.filter { it.item.id != item.id } + e }
    }

    fun finished(item: FeedItem) {
        mutate { list ->
            val prev = list.firstOrNull { it.item.id == item.id }
            list.filter { it.item.id != item.id } + Entry(item, 0, prev?.durationMs ?: 0, nowMillis(), true)
        }
    }

    /**
     * Rerun pick for when nothing new is left: the item of this type watched longest ago,
     * skipping anything [exclude] rejects (e.g. already played this session).
     */
    fun oldestFinished(type: String, exclude: (String) -> Boolean): FeedItem? =
        _entries.value.filter { it.finished && it.item.type == type && !exclude(it.item.id) }
            .minByOrNull { it.updatedAt }?.item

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
