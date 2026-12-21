package app.frontstv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.frontstv.FrontsApp
import app.frontstv.auth.Session
import app.frontstv.net.FeedItem
import app.frontstv.net.HttpException
import app.frontstv.tts.Doc
import app.frontstv.tts.Md
import app.frontstv.tts.Para
import coil.compose.AsyncImage

/** Loads an article, then shows the read-along view. Starts reading straight away. */
@Composable
fun ArticleScreen(item: FeedItem) {
    val reader = FrontsApp.instance.reader
    var doc by remember(item.id) { mutableStateOf(reader.state.value.doc?.takeIf { it.id == item.id }) }
    var error by remember(item.id) { mutableStateOf<String?>(null) }

    LaunchedEffect(item.id) {
        if (doc != null) return@LaunchedEffect
        try {
            val c = FrontsApp.instance.api.content(item.slug)
            val md = c.bodyMarkdown
            if (md.isNullOrBlank()) {
                error = if (c.access == "premium_required") "This article needs Fronts Insider. Sign in from Account."
                else "This article has no text."
                return@LaunchedEffect
            }
            val d = Md.toDoc(item.id, c.title, c.byline ?: c.authorName, c.imageUrl ?: item.imageUrl, md, item)
            doc = d
            reader.play(d)
        } catch (e: Session.NotSignedIn) {
            error = "Sign in to read members-only articles."
        } catch (e: HttpException) {
            error = "Couldn't load the article (${e.code})."
        } catch (t: Throwable) {
            error = "Couldn't load the article: ${t.message}"
        }
    }

    // Once reading, follow the reader — autoplay may have moved on to the next article.
    val rs by reader.state.collectAsState()
    val d = if (doc != null && rs.active) rs.doc else doc
    when {
        d != null -> androidx.compose.runtime.key(d.id) { ReadingScreen(d) }
        error != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(error!! + "\n\nPress Back to return.", style = Type.body.copy(color = Palette.textDim))
        }
        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Loading…", style = Type.body.copy(color = Palette.textDim))
        }
    }
}

/**
 * Read-along view. The sentence being spoken is highlighted and swept word by word in time with
 * the audio; the view keeps it centered. D-pad up/down browses paragraphs (center = read from
 * here); the controls row handles play/pause, skip, speed and stop. Back leaves (reading carries
 * on in the background with a now-reading bar on Home).
 */
@Composable
fun ReadingScreen(doc: Doc) {
    val reader = FrontsApp.instance.reader
    val s by reader.state.collectAsState()
    val isThis = s.doc?.id == doc.id
    val list = rememberLazyListState()
    val playFocus = remember { FocusRequester() }

    // Live position: polled every frame while playing so the sweep is smooth.
    var utt by remember { mutableIntStateOf(if (isThis) s.utterance else -1) }
    var frac by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isThis, s.playing, s.utterance) {
        if (!isThis) { utt = -1; return@LaunchedEffect }
        do {
            val (u, f) = reader.position()
            utt = u; frac = f
            withFrameMillis { }
        } while (s.playing)
    }

    // Follow the voice unless the user is browsing with the D-pad.
    var follow by remember { mutableStateOf(true) }
    val curPara = doc.utterances.getOrNull(utt)?.para ?: -1
    // Line-level follow: the active paragraph reports its text layout, and we keep the line
    // being spoken about a third of the way down the screen, scrolling as each line starts.
    var activeLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val density = LocalDensity.current
    val activeU = doc.utterances.getOrNull(utt)
    val spokenChar = activeU?.let { u ->
        val prefix = if (doc.paras[u.para].kind == Para.Kind.LIST) 3 else 0
        prefix + u.range.first + ((u.range.last - u.range.first + 1) * frac).toInt()
    } ?: 0
    val layout = activeLayout?.takeIf { activeU != null }
    val line = layout?.let { runCatching { it.getLineForOffset(spokenChar.coerceIn(0, it.layoutInput.text.length)) }.getOrNull() } ?: 0
    LaunchedEffect(curPara, line, follow, layout != null) {
        if (!follow || curPara < 0) return@LaunchedEffect
        val vp = list.layoutInfo.viewportSize.height
        val padTop = with(density) { 8.dp.toPx() }
        val lineTop = layout?.getLineTop(line) ?: 0f
        list.animateScrollToItem(curPara + HEADER_ITEMS, scrollOffset = (padTop + lineTop - vp * 0.34f).toInt())
    }
    LaunchedEffect(Unit) { runCatching { playFocus.requestFocus() } }

    Row(Modifier.fillMaxSize()) {
        // Left rail: artwork + controls.
        Column(
            Modifier.width(300.dp).fillMaxHeight().background(Palette.panel).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AsyncImage(
                model = doc.imageUrl, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Palette.panelHi, RoundedCornerShape(10.dp))
            )
            Text(
                when {
                    !isThis -> "Not playing"
                    s.error != null -> s.error!!
                    s.voiceLoading -> "Loading voice…"
                    s.finished -> "Finished"
                    s.buffering && s.playing -> "Preparing audio…"
                    s.playing -> "Reading aloud"
                    else -> "Paused"
                },
                style = Type.meta.copy(color = Palette.amber, fontSize = 13.sp)
            )
            s.notice?.takeIf { isThis }?.let { Text(it, style = Type.meta.copy(color = Palette.textDim, fontSize = 11.sp)) }
            ProgressLine(if (doc.utterances.isEmpty()) 0f else ((utt.coerceAtLeast(0) + frac) / doc.utterances.size))
            Spacer(Modifier.height(6.dp))
            Pill(
                if (isThis && s.playing) "❚❚  Pause" else "▶  Play",
                modifier = Modifier.fillMaxWidth().focusRequester(playFocus),
                onClick = { follow = true; if (isThis) reader.toggle() else reader.play(doc) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("⏮  Prev", modifier = Modifier.weight(1f), onClick = { follow = true; reader.prevParagraph() })
                Pill("Next  ⏭", modifier = Modifier.weight(1f), onClick = { follow = true; reader.nextParagraph() })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Speed ${"%.2g".format(s.speed)}×", modifier = Modifier.weight(1f), onClick = {
                    val speeds = listOf(0.9f, 1.0f, 1.15f, 1.3f, 1.5f)
                    val i = speeds.indexOfFirst { it >= s.speed - 0.01f }.let { if (it < 0) 0 else it }
                    reader.setSpeed(speeds[(i + 1) % speeds.size])
                })
                Pill("■  Stop", modifier = Modifier.weight(1f), onClick = { reader.stop() })
            }
            Spacer(Modifier.weight(1f))
            Text(
                "▲▼ browse · OK reads from there · ⏯ on the remote pauses · Back leaves",
                style = Type.meta.copy(color = Palette.textFaint, fontSize = 10.sp)
            )
        }

        // Text column.
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxHeight().onKeyEvent {
                if (it.type == KeyEventType.KeyDown && (it.key == Key.DirectionUp || it.key == Key.DirectionDown)) follow = false
                false
            },
            contentPadding = PaddingValues(start = 44.dp, end = 56.dp, top = 40.dp, bottom = 300.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(doc.byline?.let { "By $it" } ?: "Fronts", style = Type.meta.copy(fontSize = 13.sp))
            }
            itemsIndexed(doc.paras, key = { i, _ -> i }) { i, p ->
                ParagraphView(
                    doc = doc, index = i, para = p,
                    activeUtt = if (curPara == i) doc.utterances[utt] else null,
                    sweep = frac,
                    state = when { curPara < 0 -> 0; i < curPara -> -1; i > curPara -> 1; else -> 0 },
                    onClick = { follow = true; reader.play(doc, doc.firstUtteranceOf(i)) },
                    onLayout = { if (curPara == i) activeLayout = it },
                )
            }
        }
    }
}

private const val HEADER_ITEMS = 1

@Composable
private fun ProgressLine(f: Float) {
    val anim by animateFloatAsState(f.coerceIn(0f, 1f), label = "progress")
    Box(Modifier.fillMaxWidth().height(4.dp).background(Palette.panelHi, RoundedCornerShape(2.dp))) {
        Box(Modifier.fillMaxWidth(anim).height(4.dp).background(Palette.amber, RoundedCornerShape(2.dp)))
    }
}

@Composable
private fun ParagraphView(
    doc: Doc,
    index: Int,
    para: Para,
    activeUtt: app.frontstv.tts.Utterance?,
    sweep: Float,
    state: Int, // -1 already read, 0 current/idle, 1 upcoming
    onClick: () -> Unit,
    onLayout: (TextLayoutResult) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val base = when (para.kind) {
        Para.Kind.TITLE -> Type.display
        Para.Kind.HEADING -> Type.heading
        Para.Kind.QUOTE -> Type.body.copy(fontStyle = FontStyle.Italic)
        else -> Type.body
    }
    val dimAlpha = when (state) { -1 -> 0.55f; 1 -> 0.78f; else -> 1f }
    val text: AnnotatedString = if (activeUtt == null) AnnotatedString(if (para.kind == Para.Kind.LIST) "•  " + para.text else para.text)
    else buildAnnotatedString {
        val t = para.text
        val r = activeUtt.range
        val spokenEnd = r.first + ((r.last - r.first + 1) * sweep).toInt()
        // snap the sweep to whole words so it reads like karaoke, not a wipe
        val snapped = t.indexOf(' ', spokenEnd).let { if (it < 0 || it > r.last) r.last + 1 else it }
        if (para.kind == Para.Kind.LIST) append("•  ")
        withStyle(SpanStyle(color = Palette.text.copy(alpha = 0.62f))) { append(t.substring(0, r.first)) }
        withStyle(SpanStyle(background = Palette.highlight, color = Color.White)) { append(t.substring(r.first, snapped)) }
        withStyle(SpanStyle(background = Palette.highlight, color = Palette.text.copy(alpha = 0.72f))) { append(t.substring(snapped, r.last + 1)) }
        withStyle(SpanStyle(color = Palette.text.copy(alpha = 0.85f))) { append(t.substring(r.last + 1)) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .widthIn(max = 760.dp)
            .then(if (focused) Modifier.border(2.dp, Palette.amber.copy(alpha = 0.7f), RoundedCornerShape(10.dp)) else Modifier)
            .then(if (activeUtt != null) Modifier.background(Color(0x0FFFFFFF), RoundedCornerShape(10.dp)) else Modifier)
            .focusable(interactionSource = interaction)
            .onKeyEvent {
                if (it.type == KeyEventType.KeyUp && (it.key == Key.DirectionCenter || it.key == Key.Enter || it.key == Key.NumPadEnter)) {
                    onClick(); true
                } else false
            }
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .alpha(if (activeUtt != null) 1f else dimAlpha),
    ) {
        if (para.kind == Para.Kind.QUOTE) {
            Box(Modifier.width(4.dp).height(24.dp).background(Palette.amber))
        }
        Text(
            text, style = base, onTextLayout = onLayout,
            modifier = if (para.kind == Para.Kind.QUOTE) Modifier.padding(start = 20.dp) else Modifier,
        )
    }
}
