package app.frontstv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.frontstv.FrontsApp
import app.frontstv.tts.Remote
import app.frontstv.tts.Voices

@Composable
fun SettingsScreen(onSignIn: () -> Unit) {
    val app = FrontsApp.instance
    val acct by app.session.state.collectAsState()
    val servers by Remote.servers.collectAsState()
    val voices = remember(servers) { Voices.all(app) }
    var voice by remember { mutableStateOf(app.reader.voiceId ?: voices.firstOrNull()?.id) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 64.dp, vertical = 40.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("Account", style = Type.display) }
        item {
            Text(
                when {
                    !acct.signedIn -> "Not signed in."
                    acct.entitled == true -> "Signed in as ${acct.email} · Fronts Insider"
                    acct.entitled == false -> "Signed in as ${acct.email} · no Insider plan"
                    else -> "Signed in as ${acct.email}"
                },
                style = Type.body.copy(fontSize = 17.sp, color = Palette.textDim)
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (acct.signedIn) {
                    Pill("Sign out of this TV", modifier = Modifier.focusRequester(first), onClick = { app.reader.stop(); app.session.signOut() })
                } else {
                    Pill("Sign in with your phone", modifier = Modifier.focusRequester(first), onClick = onSignIn)
                }
            }
        }
        item { Text("Reading voice", style = Type.heading, modifier = Modifier.padding(top = 18.dp)) }
        item {
            Text(
                if (servers.isEmpty()) "Built-in voices run on the TV. A voice server on your network (see the README) adds more natural voices."
                else "Voices marked with a server name run on that computer and fall back to the built-in voice if it's off.",
                style = Type.meta.copy(fontSize = 12.sp)
            )
        }
        if (voices.isEmpty()) item { Text("No voices installed.", style = Type.meta) }
        items(voices, key = { it.id }) { v ->
            Pill(
                (if (v.id == voice) "●  " else "○  ") + v.label,
                selected = v.id == voice,
                onClick = { voice = v.id; app.reader.voiceId = v.id },
            )
        }
        item {
            Text(
                "Fronts.co TV is an unofficial app. Articles are read by an on-device voice; nothing you read is sent anywhere else.",
                style = Type.meta.copy(fontSize = 12.sp, color = Palette.textFaint), modifier = Modifier.padding(top = 24.dp)
            )
        }
    }
}
