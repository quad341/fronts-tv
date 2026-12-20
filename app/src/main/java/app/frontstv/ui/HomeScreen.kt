package app.frontstv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.frontstv.FrontsApp
import app.frontstv.net.FeedItem
import coil.compose.AsyncImage

@Composable
fun HomeScreen(
    model: HomeModel,
    onOpen: (FeedItem) -> Unit,
    onSettings: () -> Unit,
    onNowReading: () -> Unit,
) {
    val account by FrontsApp.instance.session.state.collectAsState()
    val reading by FrontsApp.instance.reader.state.collectAsState()
    val firstCard = remember { FocusRequester() }
    var requested = remember { booleanArrayOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 28.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(30.dp),
    ) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 56.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Wordmark()
                Spacer(Modifier.weight(1f))
                Pill(
                    when {
                        !account.signedIn -> "Sign in"
                        account.entitled == false -> "Account · free"
                        else -> "Account"
                    },
                    onClick = onSettings,
                )
            }
        }
        if (reading.active) {
            item { NowReadingBar(onOpen = onNowReading) }
        }
        itemsIndexed(model.rows, key = { _, r -> r.title }) { rowIndex, row ->
            Column {
                Text(row.title, style = Type.rowTitle, modifier = Modifier.padding(start = 56.dp, bottom = 14.dp))
                val err = row.error.value
                if (row.items.isEmpty()) {
                    Text(
                        err ?: "Loading…", style = Type.meta,
                        modifier = Modifier.padding(start = 56.dp).height(200.dp)
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 56.dp),
                        horizontalArrangement = Arrangement.spacedBy(22.dp),
                    ) {
                        itemsIndexed(row.items, key = { _, it -> it.id }) { i, item ->
                            FeedCard(
                                item,
                                modifier = if (rowIndex == 0 && i == 0) Modifier.focusRequester(firstCard) else Modifier,
                                onFocus = { model.onFocused(row, i) },
                                onClick = { onOpen(item) },
                            )
                        }
                    }
                }
            }
        }
    }

    val firstLoaded = model.rows.first().items.isNotEmpty()
    LaunchedEffect(firstLoaded) {
        if (firstLoaded && !requested[0]) { requested[0] = true; runCatching { firstCard.requestFocus() } }
    }
}

@Composable
fun NowReadingBar(onOpen: () -> Unit) {
    val reader = FrontsApp.instance.reader
    val s by reader.state.collectAsState()
    val doc = s.doc ?: return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 56.dp)
            .background(Palette.panel, RoundedCornerShape(12.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AsyncImage(
            model = doc.imageUrl, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(width = 96.dp, height = 54.dp).background(Palette.panelHi, RoundedCornerShape(6.dp))
        )
        Column(Modifier.weight(1f)) {
            Text(
                when {
                    s.voiceLoading -> "Loading voice…"
                    s.finished -> "Finished"
                    s.buffering && s.playing -> "Preparing…"
                    s.playing -> "Reading aloud"
                    else -> "Paused"
                },
                style = Type.meta.copy(color = Palette.amber)
            )
            Text(doc.title, style = Type.cardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Pill(if (s.playing) "❚❚  Pause" else "▶  Play", onClick = { reader.toggle() })
        Pill("■  Stop", onClick = { reader.stop() })
        Pill("Open", onClick = onOpen)
        Box(Modifier.width(4.dp))
    }
}
