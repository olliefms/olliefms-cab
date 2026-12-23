package org.olliefms.cab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.olliefms.cab.R

/** Every colour in the app. A company's own main colour (CB18) will replace [go] and [onGo] alone. */
data class Palette(
    val back: Color,
    val card: Color,
    val ink: Color,
    val dim: Color,
    val line: Color,
    val go: Color,
    val onGo: Color,
    val good: Color,
    val warn: Color,
)

val Night = Palette(
    back = Color(0xFF101715), card = Color(0xFF1D2925), ink = Color(0xFFF3F7F5), dim = Color(0xFFA9BAB4), line = Color(0xFF384841),
    go = Color(0xFF5CC3A6), onGo = Color(0xFF06231B), good = Color(0xFF7FE0C0), warn = Color(0xFFFFD48A),
)

val Day = Palette(
    back = Color(0xFFFFFFFF), card = Color(0xFFEAF1EE), ink = Color(0xFF111A17), dim = Color(0xFF4A5A55), line = Color(0xFFB9C7C1),
    go = Color(0xFF0E5A47), onGo = Color(0xFFFFFFFF), good = Color(0xFF0E5A47), warn = Color(0xFF754800),
)

val LocalPalette = staticCompositionLocalOf { Night }

/** Whether the app has a narrow pane, as beside a GPS app, rather than the tablet's whole width. */
val LocalNarrow = staticCompositionLocalOf { false }

@OptIn(ExperimentalTextApi::class)
private val Overpass = FontFamily(
    listOf(FontWeight.SemiBold, FontWeight.Bold, FontWeight.ExtraBold).map {
        Font(R.font.overpass, it, variationSettings = FontVariation.Settings(FontVariation.weight(it.weight)))
    },
)

/**
 * Lays every screen out on one of two boards, 1280 by 800 or 420 by 800, and
 * scales the board to the room there is, so that each screen fits any tablet and
 * any split. Only long notes and the like need more room: see [Rest].
 */
@Composable
fun CabTheme(day: Boolean, content: @Composable () -> Unit) {
    val palette = if (day) Day else Night
    // Inside Android's own bars, but not the keyboard, which would shrink the board as it opens.
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    BoxWithConstraints(Modifier.fillMaxSize().background(palette.back).windowInsetsPadding(bars)) {
        val narrow = maxWidth < maxHeight
        val scale = minOf(maxWidth / (if (narrow) 420.dp else 1280.dp), maxHeight / 800.dp).coerceAtLeast(0.3f)
        CompositionLocalProvider(
            // The text is far larger than Android's largest setting already: it follows the board alone.
            LocalDensity provides Density(LocalDensity.current.density * scale, 1f),
            LocalPalette provides palette,
            LocalNarrow provides narrow,
            LocalContentColor provides palette.ink,
            LocalTextStyle provides TextStyle(fontFamily = Overpass, fontWeight = FontWeight.SemiBold, color = palette.ink),
            content = content,
        )
    }
}
