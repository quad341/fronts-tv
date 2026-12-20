package app.frontstv.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

object Palette {
    val bg = Color(0xFF0D1117)
    val panel = Color(0xFF161B22)
    val panelHi = Color(0xFF21262D)
    val text = Color(0xFFE8E6E3)
    val textDim = Color(0xFF9DA3AB)
    val textFaint = Color(0xFF5F666E)
    val amber = Color(0xFFD9B36C)
    val ember = Color(0xFFE86A40)
    val highlight = Color(0x33D9B36C)
}

object Type {
    val serif = FontFamily.Serif
    val display = TextStyle(fontFamily = serif, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, color = Palette.text)
    val rowTitle = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Palette.text, letterSpacing = 0.5.sp)
    val cardTitle = TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 16.sp, color = Palette.text)
    val meta = TextStyle(fontSize = 11.sp, color = Palette.textDim)
    val body = TextStyle(fontFamily = serif, fontSize = 20.sp, lineHeight = 32.sp, color = Palette.text)
    val heading = TextStyle(fontFamily = serif, fontWeight = FontWeight.Bold, fontSize = 23.sp, lineHeight = 30.sp, color = Palette.text)
}

@Composable
fun FrontsTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.amber,
            onPrimary = Color(0xFF111111),
            surface = Palette.panel,
            onSurface = Palette.text,
            background = Palette.bg,
            onBackground = Palette.text,
            surfaceVariant = Palette.panelHi,
            onSurfaceVariant = Palette.textDim,
            border = Palette.amber,
        ),
        content = content,
    )
}
