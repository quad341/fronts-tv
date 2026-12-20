package app.frontstv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Text
import app.frontstv.net.FeedItem
import coil.compose.AsyncImage

private val cardShape = RoundedCornerShape(10.dp)

@Composable
fun FeedCard(item: FeedItem, modifier: Modifier = Modifier, onFocus: () -> Unit = {}, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(modifier.width(300.dp)) {
        Card(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() },
            shape = CardDefaults.shape(cardShape),
            border = CardDefaults.border(
                focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, Palette.amber), shape = cardShape)
            ),
            scale = CardDefaults.scale(focusedScale = 1.06f),
        ) {
            Box(Modifier.fillMaxSize().background(Palette.panelHi)) {
                AsyncImage(
                    model = item.imageUrl, contentDescription = null,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color(0xCC000000))
                    )
                )
                val badge = when (item.type) {
                    "video" -> item.durationSeconds?.let { fmtDuration(it) }
                    "podcast" -> "🎧 " + (item.durationSeconds?.let { fmtDuration(it) } ?: "Podcast")
                    "article" -> "🔊 " + (item.readingMinutes?.let { "$it min" } ?: "Listen")
                    else -> null
                }
                if (badge != null) {
                    Text(
                        badge, style = Type.meta.copy(color = Color.White, fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                            .background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
        Text(
            item.title, style = Type.cardTitle.copy(color = if (focused) Palette.text else Palette.textDim),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp).height(40.dp)
        )
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick, modifier = modifier,
        colors = ButtonDefaults.colors(
            containerColor = if (selected) Palette.amber.copy(alpha = 0.25f) else Palette.panelHi,
            contentColor = Palette.text,
            focusedContainerColor = Palette.amber,
            focusedContentColor = Color(0xFF111111),
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 18.dp, vertical = 8.dp),
    ) { Text(text, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
}

@Composable
fun Wordmark(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("FRONTS", style = Type.display.copy(fontSize = 26.sp, letterSpacing = 4.sp, lineHeight = 30.sp))
        Text("TV", style = Type.meta.copy(color = Palette.amber, fontWeight = FontWeight.Bold, letterSpacing = 3.sp))
    }
}

fun fmtDuration(s: Int): String {
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun Modifier.focusRing(focused: Boolean) =
    if (focused) this.border(2.dp, Palette.amber, RoundedCornerShape(8.dp)) else this
