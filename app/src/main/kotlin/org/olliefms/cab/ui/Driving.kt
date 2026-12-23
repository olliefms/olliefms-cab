package org.olliefms.cab.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.appointment
import org.olliefms.cab.core.clock
import org.olliefms.cab.core.etaAt
import org.olliefms.cab.core.kind
import org.olliefms.cab.core.lateBy
import org.olliefms.cab.core.span
import org.olliefms.cab.core.street
import org.olliefms.cab.core.town

/** "50 min early" and its colour; null without both an ETA and an appointment. */
@Composable
fun margin(lateBy: Long?): Pair<String, Color>? {
    val p = LocalPalette.current
    return when {
        lateBy == null -> null
        lateBy > 0 -> "${span(lateBy)} late" to p.warn
        lateBy < 0 -> "${span(lateBy)} early" to p.good
        else -> "On time" to p.good
    }
}

/**
 * The screen while the truck moves: the next stop, to be read at a glance. Nothing here can be pressed,
 * except [parked], given when the GPS has been lost for so long that the truck may be parked.
 */
@Composable
fun DrivingScreen(state: CabState, now: Instant, parked: (() -> Unit)? = null) {
    val trip = state.now
    val p = LocalPalette.current
    val narrow = LocalNarrow.current
    // Arrived and driving: the server has not seen the truck leave yet.
    val stop = trip?.ahead
    Column(
        Modifier.fillMaxSize().padding(horizontal = if (narrow) 26.dp else 48.dp, vertical = if (narrow) 24.dp else 40.dp),
        Arrangement.SpaceBetween,
    ) {
        if (stop == null) {
            Words(if (trip == null) "No trip" else "Last stop", if (narrow) 56 else 96)
            Parked(parked)
            return@Column
        }
        val miles = state.milesTo(stop, now)
        Column {
            Words(stop.kind, if (narrow) 26 else 30, color = p.dim, weight = FontWeight.Bold)
            Words(stop.name, if (narrow) 40 else 68, lines = if (parked == null && narrow) 2 else 1)
            if (stop.street.isNotBlank()) Words(stop.street, if (narrow) 30 else 48, weight = FontWeight.Bold, lines = if (parked == null) 2 else 1)
            if (stop.town.isNotBlank()) Words(stop.town, if (narrow) 30 else 48, weight = FontWeight.Bold)
        }
        // From where the truck is, before what somebody said earlier.
        val arrives = state.arrives(stop, now) ?: stop.etaAt()
        val margin = margin(arrives?.let(stop::lateBy))
        val full = parked == null
        // Side by side, each with what it means under it.
        val due: @Composable (Modifier) -> Unit = { modifier ->
            stop.appointment(now)?.let {
                val size = if (narrow) (if (full) 60 else 46) else if (it.length > 12) 60 else if (full) 110 else 92
                Column(modifier) {
                    Fact("Appointment", it, size, lines = 2)
                    if (margin != null) Words(margin.first, if (narrow) 34 else 52, color = margin.second)
                }
            }
        }
        val eta: @Composable (Modifier) -> Unit = { modifier ->
            if (arrives != null) Column(modifier) {
                val size = if (narrow) (if (full) 76 else 56) else if (full) 110 else 92
                Fact("ETA", clock(arrives, stop.timezone, now), size, color = if (margin?.second == p.warn) p.warn else p.ink, lines = 2)
                if (miles != null) Words(miles, if (narrow) 34 else 52)
            }
        }
        if (narrow) {
            eta(Modifier)
            due(Modifier)
        } else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(48.dp)) {
            due(Modifier.weight(1f))
            eta(Modifier.weight(1f))
        }
        Parked(parked)
    }
}

@Composable
private fun Parked(parked: (() -> Unit)?) {
    if (parked != null) Press("Parked", parked, Modifier.fillMaxWidth(), 104.dp, 36)
}
