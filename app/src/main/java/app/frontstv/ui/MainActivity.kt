package app.frontstv.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.setValue
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import app.frontstv.FrontsApp
import app.frontstv.net.FeedItem
import app.frontstv.player.PlayerActivity

sealed interface Screen {
    data object Home : Screen
    data class Article(val item: FeedItem) : Screen
    data object Reading : Screen          // the article currently being read aloud
    data class Series(val path: String) : Screen
    data object Pair : Screen
    data object Settings : Screen
}

class MainActivity : ComponentActivity() {

    private val reader get() = FrontsApp.instance.reader

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { FrontsTheme { App() } }
        // While reading aloud, keep the TV out of standby (the player does the same for video).
        lifecycleScope.launch {
            // Only play/pause transitions matter; the state also changes with every sentence,
            // which must not keep resetting the idle timer.
            reader.state.map { it.playing }.distinctUntilChanged().collect { playing ->
                if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                bumpIdle()
            }
        }
    }

    // ---------------------------------------------------------------- night screen while reading
    private val night = mutableStateOf(false)
    private val idleHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val goNight = Runnable { if (reader.state.value.playing) night.value = true }

    private fun bumpIdle() {
        idleHandler.removeCallbacks(goNight)
        if (reader.state.value.playing) idleHandler.postDelayed(goNight, 4 * 60_000L)
        else night.value = false
    }

    @Composable
    private fun App() {
        val stack = remember {
            mutableStateListOf<Screen>(Screen.Home).also {
                if (!FrontsApp.instance.session.signedIn) it.add(Screen.Pair)
            }
        }
        val home: HomeModel = viewModel()
        val top = stack.last()
        fun push(s: Screen) { stack.add(s) }
        fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }

        // Back always leaves the current screen; at Home it exits the app (system default).
        BackHandler(enabled = stack.size > 1) { pop() }

        fun open(item: FeedItem) {
            when (item.type) {
                "article" -> push(Screen.Article(item))
                else -> startActivity(PlayerActivity.intent(this, item))
            }
        }

        Box(Modifier.fillMaxSize().background(Palette.bg)) {
            when (top) {
                Screen.Home -> HomeScreen(
                    model = home,
                    onOpen = ::open,
                    onSettings = { push(Screen.Settings) },
                    onNowReading = { push(Screen.Reading) },
                    onSeries = { push(Screen.Series(it)) },
                )
                is Screen.Series -> SeriesScreen(path = top.path, onOpen = ::open)
                is Screen.Article -> ArticleScreen(item = top.item)
                Screen.Reading -> {
                    val rs by reader.state.collectAsState()
                    val d = rs.doc
                    if (d != null) androidx.compose.runtime.key(d.id) { ReadingScreen(d) }
                    else androidx.compose.runtime.LaunchedEffect(Unit) { pop() } // reading was stopped
                }
                Screen.Pair -> PairScreen(onDone = { pop(); home.refresh() }, onSkip = { pop() })
                Screen.Settings -> SettingsScreen(onSignIn = { pop(); push(Screen.Pair) })
            }
            if (night.value) NightOverlay(reader.state.value.doc?.title ?: "")
        }
    }

    /** Remote media keys drive the reader whenever it's active (the player has its own session). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) bumpIdle()
        if (night.value && event.keyCode != KeyEvent.KEYCODE_BACK) {
            // Any key (Back excepted, it still navigates) just wakes the screen.
            if (event.action == KeyEvent.ACTION_UP) night.value = false
            return true
        }
        if (night.value) night.value = false
        val active = reader.state.value.active
        if (active && event.action == KeyEvent.ACTION_UP) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { reader.toggle(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { reader.resume(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { reader.pause(); return true }
                KeyEvent.KEYCODE_MEDIA_STOP -> { reader.stop(); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { reader.nextParagraph(); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> { reader.prevParagraph(); return true }
            }
        }
        if (active && event.action == KeyEvent.ACTION_DOWN && event.keyCode in MEDIA_KEYS) return true
        return super.dispatchKeyEvent(event)
    }

    companion object {
        private val MEDIA_KEYS = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND,
        )
    }
}

/** OLED-safe black screen with a dim title that glides somewhere new every 45 s (no fixed pixels). */
@Composable
private fun NightOverlay(title: String) {
    val target = remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset(0.5f, 0.6f)) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(45_000)
            target.value = androidx.compose.ui.geometry.Offset(Math.random().toFloat(), Math.random().toFloat())
        }
    }
    val fx by androidx.compose.animation.core.animateFloatAsState(target.value.x, androidx.compose.animation.core.tween(6_000), label = "x")
    val fy by androidx.compose.animation.core.animateFloatAsState(target.value.y, androidx.compose.animation.core.tween(6_000), label = "y")
    var size by remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        // fx/fy pick a spot within the free space, so the whole title always stays on screen
        val freeW = maxWidth - with(density) { size.width.toDp() }
        val freeH = maxHeight - with(density) { size.height.toDp() }
        androidx.tv.material3.Text(
            "Fronts.co  ·  Reading: $title",
            color = androidx.compose.ui.graphics.Color(0x55FFFFFF),
            fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp),
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = maxWidth * 0.6f)
                .onSizeChanged { size = it }
                .offset(freeW.coerceAtLeast(0.dp) * fx, freeH.coerceAtLeast(0.dp) * fy),
        )
    }
}
