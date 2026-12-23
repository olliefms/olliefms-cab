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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.delay
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.HoursLeft
import org.olliefms.cab.core.clock
import org.olliefms.cab.core.enter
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
    val live = who.fresh(now)
    // Only what the driver set: the rest stays as the server counts it down.
    var status by rememberSaveable(who.driverId) { mutableStateOf<String?>(null) }
    var drive by rememberSaveable(who.driverId) { mutableStateOf<Long?>(null) }
    var shift by rememberSaveable(who.driverId) { mutableStateOf<Long?>(null) }
    var cycle by rememberSaveable(who.driverId) { mutableStateOf<Long?>(null) }
    val clear = {
        status = null
        drive = null
        shift = null
        cycle = null
    }
    // Set and left there, they are no longer the hours of the moment.
    LaunchedEffect(who.driverId, status, drive, shift, cycle) {
        delay(HoursLeft.LASTS.toMillis())
        clear()
    }
    val once = rememberOnce()
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(14.dp)) {
        Rest(14.dp) {
            if (state.hours.size > 1) Choices(state.hours.map { it.driverId to it.name }, who.driverId, 2, 68.dp) { picked = it }
            val at: (String) -> String? = { time -> runCatching { OffsetDateTime.parse(time).toInstant() }.getOrNull()?.let { clock(it, ZoneId.systemDefault().id, now) } }
            val since = when {
                who.asOf == null -> "not entered"
                who.drive == null -> "out of date"
                live -> who.asOf?.let(at)?.let { "entered $it" }
                else -> who.readAt?.let(at)?.let { "last known $it" }
            }
            Words(listOfNotNull("Planning only", since).joinToString(", "), 24, color = if (live) p.dim else p.warn, weight = FontWeight.Bold)
            Choices(STATUSES, status ?: who.status, if (narrow) 2 else 4, if (narrow) 60.dp else 72.dp) { status = it }
            Left("Drive left", drive, who.drive, live, HoursLeft.DRIVE) { drive = it }
            Left("Shift left", shift, who.shift, live, HoursLeft.SHIFT) { shift = it }
            Left("Cycle left", cycle, who.cycle, live, HoursLeft.CYCLE) { cycle = it }
        }
        val enter = {
            val s = status ?: who.status
            val d = drive ?: who.drive.takeIf { live }
            val w = shift ?: who.shift.takeIf { live }
            val c = cycle ?: who.cycle.takeIf { live }
            if (s == null || d == null || w == null || c == null) null else who.enter(s, d, w, c, doing.now())
        }
        val changed = listOf(status, drive, shift, cycle).any { it != null }
        Press(
            "Save",
            {
                once {
                    enter()?.let {
                        doing.act(it, "Hours saved")
                        clear()
                    }
                }
            },
            Modifier.fillMaxWidth(), if (narrow) 84.dp else 96.dp, 36, main = true, enabled = changed && enter() != null,
        )
    }
}

/** One figure. Not known, or not lately, it must be set before it can be saved: nothing is made up for the driver. */
@Composable
private fun Left(label: String, set: Long?, known: Long?, live: Boolean, most: Long, change: (Long) -> Unit) {
    val p = LocalPalette.current
    val narrow = LocalNarrow.current
    val card = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.card).padding(if (narrow) 14.dp else 20.dp, 12.dp)
    val minutes = set ?: known
    val sure = set != null || live && known != null
    val value = minutes?.let { "%d:%02d".format(java.util.Locale.US, it / 60, it % 60) } ?: "–:––"
    val ink = if (sure) p.ink else p.dim
    val buttons: @Composable (Modifier) -> Unit = { each ->
        val height = if (narrow) 60.dp else 80.dp
        if (sure) MOVES.forEach { (name, by) -> Press(name, { change(moveMinutes(minutes ?: most, by, most)) }, each, height, if (narrow) 18 else 25) }
        else Press("Set", { change(minutes ?: most) }, each, height, if (narrow) 22 else 25)
    }
    if (narrow) Column(card, Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Words(label, 24, color = p.dim, weight = FontWeight.Bold)
            Words(value, 36, color = ink)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { buttons(Modifier.weight(1f)) }
    } else Row(card, Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column {
            Words(label, 22, color = p.dim, weight = FontWeight.Bold)
            Words(value, 44, color = ink)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { buttons(Modifier.width(120.dp)) }
    }
}
