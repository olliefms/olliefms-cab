package org.olliefms.cab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import org.olliefms.cab.Truck
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.behindAndAboard
import org.olliefms.cab.core.clock
import org.olliefms.cab.core.truckLine

/** What to say about location and signal, the worst first; in a few letters where it is [tight]. */
@Composable
fun standing(state: CabState, truck: Truck, tight: Boolean = false) = LocalPalette.current.let { p ->
    when {
        !truck.on -> "Location off" to p.warn
        !truck.located -> "No GPS" to p.warn
        truck.paused -> "Location paused" to p.warn
        !state.online && state.waiting > 0 -> (if (tight) "${state.waiting} to send" else "No signal, ${state.waiting} to send") to p.warn
        !state.online -> "No signal" to p.warn
        else -> "Location on" to p.good
    }
}

@Composable
fun Bar(state: CabState, truck: Truck, now: Instant) {
    val p = LocalPalette.current
    val narrow = LocalNarrow.current
    val truckLine = state.truckLine()
    val rest = listOf(state.behindAndAboard(), state.behindAndAboard(short = true))
    Column(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 28.dp), Arrangement.Center) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(if (narrow) 16.dp else 28.dp), Alignment.CenterVertically) {
            if (!narrow) state.logo?.let { Logo(it, state.self.brand?.name.orEmpty()) }
            // No room beside the rest in a narrow pane: what follows the truck goes under it there.
            Fit(if (narrow) listOf(truckLine) else rest.map { listOf(truckLine, it).filter(String::isNotEmpty).joinToString(" / ") }, 22, Modifier.weight(1f))
            val (text, color) = standing(state, truck, tight = narrow)
            Words(text, 22, color = color, weight = FontWeight.SemiBold)
            Words(clock(now, ZoneId.systemDefault().id, now), 26)
        }
        if (narrow && rest.first().isNotEmpty()) Fit(rest, 18, Modifier.fillMaxWidth())
    }
    Box(Modifier.fillMaxWidth().height(2.dp).background(p.line))
}

/** The first of [ways] to say it that fits on the line, or the last one cut short. */
@Composable
private fun Fit(ways: List<String>, size: Int, modifier: Modifier) = BoxWithConstraints(modifier) {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.copy(fontSize = size.sp, fontWeight = FontWeight.Bold)
    val said = ways.firstOrNull { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width <= constraints.maxWidth } ?: ways.last()
    Words(said, size, weight = FontWeight.Bold)
}
