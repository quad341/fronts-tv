package app.frontstv.ui

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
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
        }
    }

    /** Remote media keys drive the reader whenever it's active (the player has its own session). */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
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
