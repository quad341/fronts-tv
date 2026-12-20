package app.frontstv.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.frontstv.FrontsApp
import app.frontstv.net.FeedItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class Row(val title: String, val type: String? = null, val channel: String? = null) {
    val items = mutableStateListOf<FeedItem>()
    var cursor: String? = null
    var exhausted = false
    var loading: Job? = null
    val error = mutableStateOf<String?>(null)
}

class HomeModel : ViewModel() {
    val rows = listOf(
        Row("Latest", type = "video"),
        Row("WarFronts", type = "video", channel = "warfronts"),
        Row("Insider", type = "video", channel = "analysis"),
        Row("HomeFronts", type = "video", channel = "homefronts"),
        Row("DefenseFronts", type = "video", channel = "defensefronts"),
        Row("Read & listen", type = "article"),
        Row("Podcasts", type = "podcast"),
    )

    val featured = androidx.compose.runtime.mutableStateOf<app.frontstv.net.Site.Featured?>(null)
    val featuredDone = androidx.compose.runtime.mutableStateOf(false)

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            featured.value = runCatching { FrontsApp.instance.site.featured() }.getOrNull()
            featuredDone.value = true
        }
        rows.forEach { it.items.clear(); it.cursor = null; it.exhausted = false; it.loading?.cancel(); it.loading = null; load(it) }
    }

    fun load(row: Row) {
        if (row.loading?.isActive == true || row.exhausted) return
        row.loading = viewModelScope.launch {
            try {
                val page = FrontsApp.instance.api.feed(type = row.type, channel = row.channel, cursor = row.cursor, limit = 20)
                val seen = row.items.map { it.id }.toHashSet()
                row.items.addAll(page.items.filter { it.id !in seen })
                row.cursor = page.nextCursor
                row.exhausted = page.nextCursor == null || page.items.isEmpty()
                row.error.value = null
            } catch (t: Throwable) {
                row.error.value = "Couldn't load: ${t.message}"
            }
        }
    }

    /** Called as focus moves along a row; fetch the next page before the user hits the end. */
    fun onFocused(row: Row, index: Int) {
        if (index >= row.items.size - 6) load(row)
    }
}
