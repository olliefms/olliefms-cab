package org.olliefms.cab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.HoursLeft
import org.olliefms.cab.core.clock
import org.olliefms.cab.core.enterHours
import org.olliefms.cab.core.moveMinutes

private val STATUSES = listOf("off_duty" to "Off duty", "sleeper" to "Sleeper", "driving" to "Driving", "on_duty" to "On duty")
private val MOVES = listOf("−1 h" to -60L, "−5 min" to -5L, "+5 min" to 5L, "+1 h" to 60L)

/** The hours each seated driver has left, read off their ELD. */
@Composable
internal fun HoursPage(state: CabState, now: Instant, doing: Doing) {
    val narrow = LocalNarrow.current
    val p = LocalPalette.current
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val who = state.hours.firstOrNull { it.driverId == picked } ?: state.hours.firstOrNull()
    if (who == null) return Words("No driver in this truck", if (narrow) 42 else 56, lines = 3)
    // Anew when others are entered or another driver is picked; a reading alone must not undo what is being set.
    var status by rememberSaveable(who.driverId, who.asOf) { mutableStateOf(who.status ?: "on_duty") }
    var drive by rememberSaveable(who.driverId, who.asOf) { mutableLongStateOf(who.drive ?: HoursLeft.DRIVE) }
    var shift by rememberSaveable(who.driverId, who.asOf) { mutableLongStateOf(who.shift ?: HoursLeft.SHIFT) }
    var cycle by rememberSaveable(who.driverId, who.asOf) { mutableLongStateOf(who.cycle ?: HoursLeft.CYCLE) }
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(14.dp)) {
        Rest(14.dp) {
            if (state.hours.size > 1) Choices(state.hours.map { it.driverId to it.name }, who.driverId, 2, 68.dp) { picked = it }
            val entered = who.asOf?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
            val since = when {
                entered == null || who.drive == null -> "not entered"
                else -> "entered ${clock(entered, ZoneId.systemDefault().id, now)}"
            }
            Words("Planning only, $since", 24, color = p.dim, weight = FontWeight.Bold)
            Left("Drive left", drive) { drive = moveMinutes(drive, it, HoursLeft.DRIVE) }
            Left("Shift left", shift) { shift = moveMinutes(shift, it, HoursLeft.SHIFT) }
            Left("Cycle left", cycle) { cycle = moveMinutes(cycle, it, HoursLeft.CYCLE) }
            Choices(STATUSES, status, if (narrow) 2 else 4, if (narrow) 60.dp else 72.dp) { status = it }
        }
        Press(
            "Save", { doing.act(enterHours(who.driverId, status, drive, shift, cycle, doing.now()), "Hours saved") },
            Modifier.fillMaxWidth(), if (narrow) 84.dp else 96.dp, 36, main = true,
        )
    }
}

@Composable
private fun Left(label: String, minutes: Long, move: (Long) -> Unit) {
    val p = LocalPalette.current
    val narrow = LocalNarrow.current
    val card = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.card).padding(if (narrow) 14.dp else 20.dp, 12.dp)
    val value = "%d:%02d".format(java.util.Locale.US, minutes / 60, minutes % 60)
    val buttons: @Composable (Modifier) -> Unit = { each ->
        MOVES.forEach { (name, by) -> Press(name, { move(by) }, each, if (narrow) 60.dp else 80.dp, if (narrow) 18 else 25) }
    }
    if (narrow) Column(card, Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Words(label, 24, color = p.dim, weight = FontWeight.Bold)
            Words(value, 36)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { buttons(Modifier.weight(1f)) }
    } else Row(card, Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column {
            Words(label, 22, color = p.dim, weight = FontWeight.Bold)
            Words(value, 44)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { buttons(Modifier.width(120.dp)) }
    }
}
