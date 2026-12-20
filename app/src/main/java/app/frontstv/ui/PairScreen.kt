package app.frontstv.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.frontstv.FrontsApp
import app.frontstv.pair.PairServer
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay

@Composable
fun PairScreen(onDone: () -> Unit, onSkip: () -> Unit) {
    val server = remember { PairServer(FrontsApp.instance.session) }
    val url = remember { server.start() }
    DisposableEffect(Unit) { onDispose { server.stop() } }
    val st by server.status.collectAsState()
    val skip = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { skip.requestFocus() } }
    LaunchedEffect(st.step) {
        if (st.step == PairServer.Step.DONE) { delay(1800); onDone() }
    }

    Row(
        Modifier.fillMaxSize().padding(horizontal = 96.dp, vertical = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(72.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Wordmark()
            Spacer(Modifier.height(8.dp))
            Text(
                when (st.step) {
                    PairServer.Step.DONE -> "You're signed in."
                    PairServer.Step.LINK_SENT -> "Check your email."
                    else -> "Sign in with your phone."
                },
                style = Type.display
            )
            val lines = when (st.step) {
                PairServer.Step.EMAIL, PairServer.Step.WORKING -> listOf(
                    "1.  Scan the code with your phone's camera.",
                    "2.  Enter the email you use for Fronts.",
                    "3.  In the email Fronts sends, press and hold the link, copy it, and paste it on your phone.",
                )
                PairServer.Step.LINK_SENT -> listOf(
                    "Fronts emailed a sign-in link to ${st.email}.",
                    "Press and hold the link, choose Copy Link, and paste it into the page on your phone.",
                    "Don't tap the link — that signs in the phone instead of the TV.",
                )
                PairServer.Step.DONE -> listOf("Loading your Fronts…")
            }
            lines.forEach { Text(it, style = Type.body.copy(fontSize = 22.sp, lineHeight = 32.sp, color = Palette.textDim)) }
            st.message?.let { Text(it, style = Type.body.copy(fontSize = 20.sp, color = Palette.ember)) }
            Spacer(Modifier.height(18.dp))
            Pill("Browse without signing in", modifier = Modifier.focusRequester(skip), onClick = onSkip)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (url == null) {
                Text("Connect the TV to your network to sign in.", style = Type.body)
            } else {
                val bmp = remember(url) { qr(url, 600) }
                Box(Modifier.background(androidx.compose.ui.graphics.Color.White, RoundedCornerShape(16.dp)).padding(18.dp)) {
                    Image(bmp.asImageBitmap(), null, Modifier.size(320.dp), filterQuality = FilterQuality.None)
                }
                Text(url.substringBefore("?"), style = Type.meta.copy(fontSize = 16.sp))
                Text(
                    if (st.phoneSeen) "Phone connected ✓" else "Waiting for your phone…",
                    style = Type.meta.copy(fontSize = 16.sp, color = if (st.phoneSeen) Palette.amber else Palette.textFaint)
                )
            }
            Spacer(Modifier.width(1.dp))
        }
    }
}

private fun qr(text: String, px: Int): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, px, px, mapOf(EncodeHintType.MARGIN to 0))
    val bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.RGB_565)
    for (y in 0 until m.height) for (x in 0 until m.width) bmp.setPixel(x, y, if (m[x, y]) 0xFF000000.toInt() else -1)
    return bmp
}
