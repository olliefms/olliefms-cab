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
fun margin(lateBy: Long?): Triple<String, String, Color>? {
    val p = LocalPalette.current
    return when {
        lateBy == null -> null
        lateBy > 0 -> Triple("Late", span(lateBy), p.warn)
        lateBy < 0 -> Triple("Early", span(lateBy), p.good)
        else -> Triple("On time", span(0), p.good)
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
            if (narrow && miles != null) Words(miles, 48, Modifier.padding(top = 10.dp))
        }
        val eta = stop.etaAt()?.let { clock(it, stop.timezone, now) }
        val appointment = stop.appointment(now)
        val margin = margin(stop.etaAt()?.let(stop::lateBy))
        if (narrow) {
            if (eta != null) Fact("Arrive", eta, if (parked == null) 76 else 56, lines = 2)
            if (margin != null) Fact(margin.first, margin.second, if (parked == null) 60 else 46, color = margin.third)
            if (appointment != null) Fact("Appointment", appointment, if (eta == null) 64 else 46, lines = 2)
        } else {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.Bottom) {
                if (eta != null) Fact("Arrive", eta, if (parked == null) 170 else 96, Modifier.weight(1f, fill = false))
                if (miles != null) Words(miles, if (eta == null) 110 else 72, Modifier.padding(bottom = 22.dp))
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                if (appointment != null) Fact("Appointment", appointment, if (eta == null) 110 else 72, Modifier.weight(1f, fill = false), lines = 2)
                if (margin != null) Fact(margin.first, margin.second, 72, color = margin.third)
            }
        }
        Parked(parked)
    }
}

@Composable
private fun Parked(parked: (() -> Unit)?) {
    if (parked != null) Press("Parked", parked, Modifier.fillMaxWidth(), 104.dp, 36)
}
