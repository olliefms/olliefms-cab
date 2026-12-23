package org.olliefms.cab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import org.olliefms.cab.Truck
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.clock

/** What to say about location and signal, the worst first. */
@Composable
fun standing(state: CabState, truck: Truck) = LocalPalette.current.let { p ->
    when {
        !truck.on -> "Location off" to p.warn
        !truck.located -> "No GPS" to p.warn
        truck.paused -> "Location paused" to p.warn
        !state.online -> (if (state.waiting > 0) "No signal, ${state.waiting} to send" else "No signal") to p.warn
        else -> "Location on" to p.good
    }
}

@Composable
fun Bar(state: CabState, truck: Truck, now: Instant) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 28.dp), Arrangement.spacedBy(28.dp), Alignment.CenterVertically) {
        state.logo?.let { Logo(it, state.self.brand?.name.orEmpty()) }
        state.self.truck?.unitNumber?.let { Words("Truck $it", 22) }
        Words(state.self.roster.mapNotNull { it.name }.joinToString(", "), 22, Modifier.weight(1f), weight = FontWeight.SemiBold)
        val (text, color) = standing(state, truck)
        Words(text, 22, color = color, weight = FontWeight.SemiBold)
        Words(clock(now, ZoneId.systemDefault().id, now), 26)
    }
    Box(Modifier.fillMaxWidth().height(2.dp).background(p.line))
}
