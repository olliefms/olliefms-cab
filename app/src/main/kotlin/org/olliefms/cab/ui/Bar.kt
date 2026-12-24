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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** What is wrong with location or signal, the worst first. Null when nothing is. */
private fun wrong(state: CabState, truck: Truck): String? = when {
    !truck.on -> "Location off"
    !truck.located -> "No GPS"
    truck.paused -> "Location paused"
    state.shut != null -> if (state.waiting > 0) "${state.shut}, ${state.waiting} to send" else state.shut
    !state.online -> if (state.waiting > 0) "No signal, ${state.waiting} to send" else "No signal"
    else -> null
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
    val wrong = wrong(state, truck)
    if (LocalNarrow.current) {
        val names = !truck.driving && aboard.first().isNotEmpty()
        // A colour of its own needs an edge below the words.
        val edge = if (p.nav != p.back && (names || wrong != null)) 10.dp else 0.dp
        Column(Modifier.fillMaxWidth().background(p.nav).then(tap).padding(horizontal = 26.dp).padding(bottom = edge)) {
            if (names) Fit(aboard, 18, Modifier.fillMaxWidth().padding(top = 10.dp), lines = 2)
            if (wrong != null) Words(wrong, 22, Modifier.padding(top = 8.dp), p.navWarn, FontWeight.Bold)
        }
        return
    }
    Row(Modifier.fillMaxWidth().height(64.dp).background(p.nav).then(tap).padding(horizontal = 28.dp), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
        state.logo?.let { Logo(it, state.self.brand?.name.orEmpty()) }
        Fit(aboard, 22, Modifier.weight(1f))
        if (wrong == null) Words("Location on", 22, color = p.navFine, weight = FontWeight.SemiBold)
        // A label of its own: among any company's colours it stands out by more than its own.
        else Words(wrong, 22, Modifier.clip(RoundedCornerShape(10.dp)).background(p.navWarn).padding(horizontal = 12.dp, vertical = 5.dp), p.nav, FontWeight.Bold)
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
