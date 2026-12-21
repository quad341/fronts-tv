package app.frontstv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    onSeries: (String) -> Unit,
) {
    val account by FrontsApp.instance.session.state.collectAsState()
    val reading by FrontsApp.instance.reader.state.collectAsState()
    val hist by FrontsApp.instance.history.entries.collectAsState()
    val resume = remember(hist) { FrontsApp.instance.history.inProgress().take(20) }
    val firstCard = remember { FocusRequester() }
    val heroFocus = remember { FocusRequester() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var requested = remember { booleanArrayOf(false) }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 22.dp, bottom = 40.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 48.dp),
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
        model.featured.value?.let { f ->
            item(key = "featured") { FeaturedHero(f, heroFocus, onOpen, onSeries) }
        }
        if (resume.isNotEmpty()) {
            item(key = "continue") {
                Column {
                    Text("Continue watching", style = Type.rowTitle, modifier = Modifier.padding(start = 48.dp, bottom = 10.dp))
                    LazyRow(contentPadding = PaddingValues(horizontal = 48.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        itemsIndexed(resume, key = { _, e -> "c" + e.item.id }) { _, e -> FeedCard(e.item, onClick = { onOpen(e.item) }) }
                    }
                }
            }
        }
        itemsIndexed(model.rows, key = { _, r -> r.title }) { rowIndex, row ->
            Column {
                Text(row.title, style = Type.rowTitle, modifier = Modifier.padding(start = 48.dp, bottom = 10.dp))
                val err = row.error.value
                if (row.items.isEmpty()) {
                    Text(
                        err ?: "Loading…", style = Type.meta,
                        modifier = Modifier.padding(start = 48.dp).height(160.dp)
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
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

    // Initial focus: the featured "Watch" button if there is one, else the first card.
    val hero = model.featured.value
    val ready = model.featuredDone.value && (hero != null || model.rows.first().items.isNotEmpty())
    LaunchedEffect(ready) {
        if (!ready || requested[0]) return@LaunchedEffect
        requested[0] = true
        listState.scrollToItem(0)
        kotlinx.coroutines.delay(50)
        runCatching { if (hero?.watch != null) heroFocus.requestFocus() else firstCard.requestFocus() }
        kotlinx.coroutines.delay(120)
        listState.scrollToItem(0) // keep the header in view; focusing scrolls the list
    }
}

@Composable
fun NowReadingBar(onOpen: () -> Unit) {
    val reader = FrontsApp.instance.reader
    val s by reader.state.collectAsState()
    val doc = s.doc ?: return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 48.dp)
            .background(Palette.panel, RoundedCornerShape(12.dp)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AsyncImage(
            model = doc.imageUrl, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(width = 80.dp, height = 45.dp).background(Palette.panelHi, RoundedCornerShape(6.dp))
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

@Composable
private fun FeaturedHero(
    f: app.frontstv.net.Site.Featured,
    focus: FocusRequester,
    onOpen: (FeedItem) -> Unit,
    onSeries: (String) -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 48.dp).height(250.dp)
            .background(Palette.panel, RoundedCornerShape(14.dp))
    ) {
        AsyncImage(
            model = f.imageUrl, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp))
        )
        Box(
            Modifier.fillMaxSize().background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(
                    0.0f to Palette.panel, 0.44f to Palette.panel, 0.60f to Palette.panel.copy(alpha = 0.55f), 0.78f to androidx.compose.ui.graphics.Color.Transparent
                )
            )
        )
        Column(
            Modifier.fillMaxHeight().width(390.dp).padding(start = 28.dp, top = 22.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (f.seriesPath != null) "FEATURED SERIES" else "FEATURED",
                style = Type.meta.copy(color = Palette.amber, letterSpacing = androidx.compose.ui.unit.TextUnit(2f, androidx.compose.ui.unit.TextUnitType.Sp))
            )
            Text(f.title, style = Type.display.copy(fontSize = 26.sp, lineHeight = 31.sp, shadow = heroShadow), maxLines = 2, overflow = TextOverflow.Ellipsis)
            f.description?.let {
                Text(it, style = Type.cardTitle.copy(color = Palette.text.copy(alpha = 0.8f), fontSize = 13.sp, lineHeight = 18.sp, shadow = heroShadow), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                f.watch?.let { w ->
                    val label = Regex("""\((Part [^)]+)\)""").find(w.title)?.groupValues?.get(1)
                        ?: Regex("""part-([a-z]+)/?$""").find(w.slug)?.groupValues?.get(1)?.let { "Part ${it.replaceFirstChar(Char::uppercase)}" }
                    Pill("▶  Watch" + (label?.let { " $it" } ?: ""), modifier = Modifier.focusRequester(focus), onClick = { onOpen(w) })
                }
                f.seriesPath?.let { p -> Pill("All parts", onClick = { onSeries(p) }) }
            }
        }
    }
}

@Composable
fun SeriesScreen(path: String, onOpen: (FeedItem) -> Unit) {
    var series by remember { androidx.compose.runtime.mutableStateOf<app.frontstv.net.Site.Series?>(null) }
    var error by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(path) {
        runCatching { FrontsApp.instance.site.series(path) }
            .onSuccess { series = it; if (it == null) error = "Couldn't find this series." }
            .onFailure { error = "Couldn't load the series: ${it.message}" }
    }
    LaunchedEffect(series) { if (series != null) runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize().padding(vertical = 40.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text(series?.title ?: "Loading…", style = Type.display, modifier = Modifier.padding(horizontal = 48.dp))
        error?.let { Text(it, style = Type.meta, modifier = Modifier.padding(horizontal = 48.dp)) }
        series?.let { s ->
            Text(
                "${s.parts.size} parts so far · plays straight through, one part after another",
                style = Type.meta.copy(fontSize = 13.sp), modifier = Modifier.padding(horizontal = 48.dp)
            )
            LazyRow(contentPadding = PaddingValues(horizontal = 48.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                itemsIndexed(s.parts, key = { _, it -> it.id }) { i, item ->
                    FeedCard(item, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier, onClick = { onOpen(item) })
                }
            }
        }
    }
}

private val heroShadow = androidx.compose.ui.graphics.Shadow(
    color = androidx.compose.ui.graphics.Color(0xCC000000), offset = androidx.compose.ui.geometry.Offset(0f, 2f), blurRadius = 10f
)
