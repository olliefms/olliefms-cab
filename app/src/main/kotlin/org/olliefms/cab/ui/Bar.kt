package org.olliefms.cab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import org.olliefms.cab.Truck
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.aboard
import org.olliefms.cab.core.clock

/** What to say about location and signal, the worst first. */
@Composable
private fun standing(state: CabState, truck: Truck) = LocalPalette.current.let { p ->
    when {
        !truck.on -> "Location off" to p.navWarn
        !truck.located -> "No GPS" to p.navWarn
        truck.paused -> "Location paused" to p.navWarn
        state.shut != null -> (if (state.waiting > 0) "${state.shut}, ${state.waiting} to send" else state.shut.orEmpty()) to p.navWarn
        !state.online -> (if (state.waiting > 0) "No signal, ${state.waiting} to send" else "No signal") to p.navWarn
        else -> "Location on" to p.navFine
    }
}

/**
 * The top of every screen: the truck, what it pulls and who is in it, and how location and signal stand.
 * A tap on it, while parked, opens [about].
 * Beside another app it is one small line, only while parked, and what is wrong goes under it.
 */
@Composable
fun Bar(state: CabState, truck: Truck, now: Instant, about: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val tap = if (about == null) Modifier else Modifier.clickable(onClickLabel = "About", role = Role.Button, onClick = about)
    val aboard = listOf(state.aboard(), state.aboard(short = true))
    val (text, color) = standing(state, truck)
    if (LocalNarrow.current) {
        val names = !truck.driving && aboard.first().isNotEmpty()
        val wrong = !truck.on || !truck.located || truck.paused || !state.online || state.shut != null
        // A colour of its own needs an edge below the words.
        val edge = if (p.nav != p.back && (names || wrong)) 10.dp else 0.dp
        Column(Modifier.fillMaxWidth().background(p.nav).then(tap).padding(horizontal = 26.dp).padding(bottom = edge)) {
            if (names) Fit(aboard, 18, Modifier.fillMaxWidth().padding(top = 10.dp), lines = 2)
            if (wrong) Words(text, 22, Modifier.padding(top = 8.dp), color, FontWeight.Bold)
        }
        return
    }
    Row(Modifier.fillMaxWidth().height(64.dp).background(p.nav).then(tap).padding(horizontal = 28.dp), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
        state.logo?.let { Logo(it, state.self.brand?.name.orEmpty()) }
        Fit(aboard, 22, Modifier.weight(1f))
        // What is wrong stands out by more than its colour.
        Words(text, 22, color = color, weight = if (color == p.navWarn) FontWeight.ExtraBold else FontWeight.SemiBold)
        Words(clock(now, ZoneId.systemDefault().id, now), 26, color = p.onNav)
    }
    Box(Modifier.fillMaxWidth().height(2.dp).background(p.line))
}

/** The first of [ways] to say it that fits on the line, or the last one on as many [lines] as it may have. */
@Composable
private fun Fit(ways: List<String>, size: Int, modifier: Modifier, lines: Int = 1) = BoxWithConstraints(modifier) {
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current.copy(fontSize = size.sp, fontWeight = FontWeight.Bold)
    val said = ways.firstOrNull { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width <= constraints.maxWidth } ?: ways.last()
    Words(said, size, color = LocalPalette.current.onNav, weight = FontWeight.Bold, lines = lines)
}
