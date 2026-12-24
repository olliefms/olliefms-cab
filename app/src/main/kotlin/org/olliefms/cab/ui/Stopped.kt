package org.olliefms.cab.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.File
import java.time.Instant
import org.olliefms.cab.core.Action
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.CallStatus
import org.olliefms.cab.core.PaperPage
import org.olliefms.cab.core.Standing
import org.olliefms.cab.core.TabletChoices
import org.olliefms.cab.core.Tip
import org.olliefms.cab.core.TripNow
import org.olliefms.cab.core.appointment
import org.olliefms.cab.core.arrivedAt
import org.olliefms.cab.core.clock
import org.olliefms.cab.core.details
import org.olliefms.cab.core.eta
import org.olliefms.cab.core.etaAt
import org.olliefms.cab.core.handling
import org.olliefms.cab.core.idle
import org.olliefms.cab.core.kind
import org.olliefms.cab.core.lateBy
import org.olliefms.cab.core.leftAt
import org.olliefms.cab.core.moveEta
import org.olliefms.cab.core.news
import org.olliefms.cab.core.place
import org.olliefms.cab.core.stamp
import org.olliefms.cab.core.street
import org.olliefms.cab.core.town
import org.olliefms.sdk.models.AvailableTrailer
import org.olliefms.sdk.models.TripStop

/** What the screens can ask for. */
interface Doing {
    /** Does it, with [said] shown and Undo beside it. */
    fun act(action: Action, said: String)
    fun checkCall(now: TripNow, status: CallStatus, reason: String?, eta: Instant?)
    fun navigate(stop: TripStop)

    /** A page of the permit book kept on the tablet, or null. */
    fun paper(page: PaperPage): File?

    /** Opens a `geo:` link. */
    fun map(geo: String)
    fun now(): Instant

    /** Free trailers by the start of their number; null without an answer. */
    suspend fun findTrailers(unit: String): List<AvailableTrailer>?
}

private enum class Tab(val label: String, val short: String = label) {
    TRIP("Trip"), CALL("Check call", "Call"), TRAILER("Trailer"), HOURS("Hours"), PERMITS("Permits");

    fun on(choices: TabletChoices) = when (this) {
        TRIP -> choices.trip
        CALL -> choices.checkCalls
        TRAILER -> choices.trailers
        HOURS -> choices.hours
        PERMITS -> choices.permitBook
    }
}

/**
 * The screen while the truck stands: the trip and what the company has switched on.
 * [notice] goes before news of a trip that changed, which waits.
 */
@Composable
fun StoppedScreen(state: CabState, now: Instant, doing: Doing, notice: (@Composable () -> Unit)? = null) {
    val news = remember(state.unconfirmed, now) { state.news(now) }
    var reading by remember { mutableStateOf(false) }
    if (news.isEmpty()) reading = false
    val tabs = Tab.entries.filter { it.on(state.self.tablet) }
    var picked by rememberSaveable { mutableStateOf(Tab.TRIP) }
    val tab = if (picked in tabs) picked else tabs.firstOrNull()
    val pick = { to: Tab ->
        picked = to
        reading = false
    }
    val narrow = LocalNarrow.current
    val page: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, Arrangement.spacedBy(18.dp)) {
            Box(Modifier.weight(1f)) {
                val trip = state.now
                when {
                    reading && news.isNotEmpty() -> NewsPage(news.first(), state.self.roster.size > 1 || state.unconfirmed.distinctBy { it.driver.id }.size > 1, doing) { reading = false }
                    tab == null -> Unit
                    tab == Tab.TRAILER -> TrailerPage(state, doing)
                    tab == Tab.HOURS -> HoursPage(state, now, doing)
                    tab == Tab.PERMITS -> PapersPage(state, now, doing)
                    trip == null -> Words(state.idle(), if (narrow) 48 else 64, lines = 6)
                    tab == Tab.TRIP -> TripPage(state, trip, now, doing)
                    else -> CallPage(trip, trip.ahead?.let { state.eta(it, now, driving = false) }, now) { status, reason, eta ->
                        doing.checkCall(trip, status, reason, eta)
                        picked = Tab.TRIP
                    }
                }
            }
            if (notice != null) notice()
            else if (news.isNotEmpty() && !reading) Notice(news.first().title, "See", { reading = true })
            if (narrow && tabs.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(if (tabs.size > 2) 8.dp else 12.dp)) {
                tabs.forEach { Press(if (tabs.size > 2) it.short else it.label, { pick(it) }, Modifier.weight(1f), size = if (tabs.size > 4) 17 else if (tabs.size > 2) 21 else 26, chosen = it == tab) }
            }
        }
    }
    val p = LocalPalette.current
    // The page stands in one place whatever the width, so turning the tablet loses nothing typed or opened.
    Row(Modifier.fillMaxSize()) {
        if (!narrow && tabs.size > 1) {
            Column(Modifier.width(208.dp).padding(horizontal = 12.dp, vertical = 14.dp), Arrangement.spacedBy(8.dp)) {
                tabs.forEach {
                    val on = it == tab
                    Box(
                        Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(12.dp)).background(if (on) p.ink else p.back)
                            .selectable(on, role = Role.Tab) { pick(it) }.padding(horizontal = 18.dp),
                        Alignment.CenterStart,
                    ) { Label(it.label, 26, if (on) p.back else p.ink, FontWeight.Bold) }
                }
            }
            Box(Modifier.width(2.dp).fillMaxHeight().background(p.line))
        }
        page(Modifier.weight(1f).fillMaxHeight().padding(horizontal = if (narrow) 26.dp else 32.dp, vertical = if (narrow) 22.dp else 26.dp))
    }
}

@Composable
private fun TripPage(state: CabState, trip: TripNow, now: Instant, doing: Doing) {
    val current = trip.current ?: return
    // Any stop can be looked at. The current one shows again when the truck goes on, or when the
    // app was out of sight: a drive behind a GPS app may lie between.
    var picked by remember(current.id) { mutableStateOf(current.id) }
    val first = (trip.stops.indexOf(current) - 1).coerceAtLeast(0)
    val list = key(trip.trip.id) { rememberLazyListState(first) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        picked = current.id
        list.requestScrollToItem(first)
    }
    // The list moves under the finger: the second tap of two must not pick another stop.
    val once = rememberOnce(400)
    val stop = trip.stops.find { it.id == picked } ?: current
    val page: @Composable (Modifier) -> Unit = { StopPage(state, trip, stop, now, doing, { id -> picked = id }, it) }
    if (LocalNarrow.current) return page(Modifier.fillMaxSize())
    val p = LocalPalette.current
    Row(Modifier.fillMaxSize(), Arrangement.spacedBy(32.dp)) {
        page(Modifier.weight(3f).fillMaxHeight())
        Column(Modifier.weight(2f).fillMaxHeight()) {
            // Stops not wholly in view, which the list has above and below.
            val hidden by remember(list, trip.stops.size) {
                derivedStateOf {
                    val seen = list.layoutInfo.run { visibleItemsInfo.filter { it.offset >= viewportStartOffset - 1 && it.offset + it.size <= viewportEndOffset + 1 } }
                    if (seen.isEmpty()) 0 to 0 else seen.first().index to trip.stops.size - 1 - seen.last().index
                }
            }
            // A stop picked by a button, or cut off at an edge, comes into view with the one before it.
            LaunchedEffect(list, stop.id) {
                val at = trip.stops.indexOf(stop)
                if (at < hidden.first || at >= trip.stops.size - hidden.second) list.animateScrollToItem((at - 1).coerceAtLeast(0))
            }
            Words("Trip ${trip.trip.tripNumber}", 24, Modifier.padding(bottom = 6.dp), p.dim, FontWeight.Bold)
            // Both lines keep their place at the ends of the list, so that nothing jumps under the finger.
            val long = list.canScrollForward || list.canScrollBackward
            if (long) Words(if (hidden.first > 0) "${hidden.first} more above" else "", 21, Modifier.padding(16.dp, 10.dp), p.dim, FontWeight.Bold)
            LazyColumn(Modifier.weight(1f, fill = false), list) { items(trip.stops, { it.id }) { s ->
                val left = s.actualDeparture != null
                val standing = trip.placeOf(s)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (s == stop) p.card else p.back)
                        .then(if (s == stop) Modifier.border(2.dp, p.dim, RoundedCornerShape(12.dp)) else Modifier)
                        .selectable(s == stop, role = Role.Tab) { once { picked = s.id } }
                        .semantics { stateDescription = standing.label }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    Arrangement.spacedBy(14.dp),
                ) {
                    Mark(standing, Modifier.padding(top = 3.dp))
                    Column(Modifier.weight(1f)) {
                        val ink = if (left) p.dim else p.ink
                        Words(s.name, 26, color = ink, weight = FontWeight.Bold)
                        listOf(s.street, s.town).filter { it.isNotBlank() }.forEach { Words(it, 21, color = ink, weight = FontWeight.SemiBold) }
                        Words(listOfNotNull(s.kind, if (left) "left" else s.appointment(now)).joinToString(", "), 21, color = ink, weight = FontWeight.SemiBold, lines = 2)
                    }
                }
            } }
            if (long) Words(if (hidden.second > 0) "${hidden.second} more below" else "", 21, Modifier.padding(16.dp, 10.dp), p.dim, FontWeight.Bold)
        }
    }
}

@Composable
private fun StopPage(state: CabState, trip: TripNow, stop: TripStop, now: Instant, doing: Doing, look: (String) -> Unit, modifier: Modifier) {
    val p = LocalPalette.current
    val narrow = LocalNarrow.current
    val arrived = stop.arrivedAt()
    val left = stop.leftAt()
    val eta = state.eta(stop, now, driving = false)
    val miles = state.milesLeft(stop, now)?.takeIf { arrived == null }
    val tips = state.tipsAt(stop, now)
    // One button takes the other's place: the second tap of two must not press it.
    val once = rememberOnce()
    Column(modifier, Arrangement.spacedBy(16.dp)) {
        // A new stop starts at its top.
        key(stop.id) {
            Rest(16.dp) {
                if (narrow && trip.stops.size > 1) Turn(trip.stops, stop, look)
                Column {
                    Row(Modifier.padding(bottom = 6.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                        Badge(trip.placeOf(stop))
                        Words(stop.handling, 24, color = p.dim, weight = FontWeight.Bold, lines = 2)
                    }
                    Words(stop.name, if (narrow) 40 else 50, lines = 2)
                    if (stop.street.isNotBlank()) Words(stop.street, 26, weight = FontWeight.SemiBold, lines = 2)
                    Words(stop.town, 26, weight = FontWeight.SemiBold)
                }
                val appointment: @Composable (Modifier) -> Unit = { each ->
                    val due = stop.appointment(now) ?: if (stop.unscheduled) "Not set" else null
                    if (due != null) Fact(if (stop.appointmentKind == "fcfs") "FCFS" else "Appointment", due, 36, each, lines = 3)
                }
                // A narrow pane has no room for three side by side.
                val apart = narrow && miles != null && eta != null
                if (apart) appointment(Modifier)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val each = Modifier.weight(1f)
                    if (!apart) appointment(each)
                    when {
                        left != null -> Fact("Left", clock(left, stop.timezone, now), 36, each, lines = 2)
                        arrived != null -> Fact("Arrived", clock(arrived, stop.timezone, now), 36, each, lines = 2)
                        eta != null -> Fact("ETA", clock(eta, stop.timezone, now), 36, each, if ((stop.lateBy(eta) ?: 0) > 0) p.warn else p.good, lines = 2)
                    }
                    // As wide as it needs, which leaves a day and time on one line.
                    if (miles != null) Fact("Miles left", miles, 36)
                }
                tips.filter { it.hazard }.takeIf { it.isNotEmpty() }?.let { Tips(it, doing, Modifier.border(3.dp, p.warn, RoundedCornerShape(14.dp))) }
                val notes = stop.details()
                if (notes.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card).padding(18.dp, 14.dp)) {
                        Words(notes.joinToString("\n"), 24, weight = FontWeight.SemiBold, lines = Int.MAX_VALUE)
                    }
                }
                tips.filterNot { it.hazard }.takeIf { it.isNotEmpty() }?.let { Tips(it, doing) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val each = Modifier.weight(1f)
            val tell: (String, (String) -> Action) -> Unit = { said, action ->
                once {
                    val at = doing.now()
                    doing.act(action(at.stamp()), "$said ${clock(at, stop.timezone, at)}")
                }
            }
            if (stop.id != trip.current?.id) {
                // Arrive takes its place.
                Press((if (trip.arrived) Standing.CURRENT else Standing.NEXT).label, { once { trip.current?.let { look(it.id) } } }, each, 104.dp, if (narrow) 26 else 30)
                Press("Navigate", { doing.navigate(stop) }, each, 104.dp, if (narrow) 26 else 30)
            } else if (arrived == null) {
                Press("Arrive", { tell("Arrived") { Action.Arrive(trip.trip.id, stop.id, it) } }, each, 104.dp, 36, main = true)
                Press("Navigate", { doing.navigate(stop) }, each, 104.dp, if (narrow) 26 else 30)
            } else {
                Press("Depart", { tell("Departed") { Action.Depart(trip.trip.id, stop.id, it) } }, each, 104.dp, 36, main = true)
            }
        }
    }
}

/** A tick for a stop left, a full dot for the one the truck is at, an arrow for the next, a ring for one further on. */
@Composable
private fun Mark(standing: Standing, modifier: Modifier) {
    val p = LocalPalette.current
    Canvas(modifier.size(24.dp)) {
        val wide = 3.5.dp.toPx()
        when (standing) {
            Standing.PAST -> {
                val turn = Offset(size.width * 0.38f, size.height * 0.8f)
                drawLine(p.dim, Offset(size.width * 0.08f, size.height * 0.52f), turn, wide, StrokeCap.Round)
                drawLine(p.dim, turn, Offset(size.width * 0.92f, size.height * 0.2f), wide, StrokeCap.Round)
            }
            Standing.CURRENT -> drawCircle(p.go)
            Standing.NEXT -> {
                val tip = Offset(size.width * 0.94f, size.height / 2)
                drawLine(p.go, Offset(size.width * 0.08f, size.height / 2), tip, wide, StrokeCap.Round)
                drawLine(p.go, Offset(size.width * 0.58f, size.height * 0.16f), tip, wide, StrokeCap.Round)
                drawLine(p.go, Offset(size.width * 0.58f, size.height * 0.84f), tip, wide, StrokeCap.Round)
            }
            Standing.FUTURE -> drawCircle(p.dim, size.minDimension / 2 - wide / 2, style = Stroke(wide))
        }
    }
}

/** Says which stop is on the screen: only the one to go to or at is filled in. */
@Composable
private fun Badge(standing: Standing) {
    val p = LocalPalette.current
    val here = standing == Standing.CURRENT || standing == Standing.NEXT
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.clip(shape).then(if (here) Modifier.background(p.go) else Modifier.border(2.dp, p.dim, shape)).padding(horizontal = 12.dp, vertical = 5.dp),
    ) { Label(standing.label, 22, if (here) p.onGo else p.ink, FontWeight.Bold) }
}

/** The way to the other stops where there is no room for their list. */
@Composable
private fun Turn(stops: List<TripStop>, stop: TripStop, look: (String) -> Unit) {
    val at = stops.indexOf(stop)
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        val button: @Composable (String, TripStop?) -> Unit = { label, to ->
            Box(Modifier.width(112.dp)) { if (to != null) Press(label, { look(to.id) }, Modifier.fillMaxWidth(), 60.dp, 21) }
        }
        button("Earlier", stops.getOrNull(at - 1))
        Words("Stop ${at + 1} of ${stops.size}", 22, color = LocalPalette.current.dim, weight = FontWeight.Bold)
        button("Later", stops.getOrNull(at + 1))
    }
}

private const val ONCE = 1_000L

/** Runs what it is given, but not within [gap] milliseconds of the last. */
@Composable
internal fun rememberOnce(gap: Long = ONCE): (() -> Unit) -> Unit {
    var pressed by remember { mutableLongStateOf(-gap) }
    return { run ->
        val at = SystemClock.uptimeMillis()
        if (at - pressed >= gap) {
            pressed = at
            run()
        }
    }
}

@Composable
private fun Tips(tips: List<Tip>, doing: Doing, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card).padding(18.dp, 14.dp), Arrangement.spacedBy(12.dp)) {
        tips.forEach {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Words(it.text, 24, color = if (it.hazard) p.warn else p.ink, weight = FontWeight.Bold, lines = Int.MAX_VALUE)
                    Words(it.trust, 20, color = p.dim, weight = FontWeight.SemiBold, lines = 2)
                }
                it.geo?.let { geo -> Press("Map", { doing.map(geo) }, Modifier.width(96.dp), 64.dp, 24) }
            }
        }
    }
}

private val REASONS = listOf(
    "Traffic" to "traffic", "Weather" to "weather", "Breakdown" to "breakdown",
    "Shipper or receiver" to "shipper_receiver", "Hours" to "hours_of_service", "Other" to "other",
)

private val STEPS = listOf("−1 h" to -60L, "−15 min" to -15L, "+15 min" to 15L, "+1 h" to 60L)

@Composable
private fun CallPage(trip: TripNow, known: Instant?, now: Instant, send: (CallStatus, String?, Instant?) -> Unit) {
    val p = LocalPalette.current
    val narrow = LocalNarrow.current
    var status by rememberSaveable { mutableStateOf(CallStatus.ON_SCHEDULE) }
    var reason by rememberSaveable { mutableStateOf<String?>(null) }
    // Epoch seconds; null while the driver has left the ETA alone.
    var moved by rememberSaveable(trip.ahead?.id) { mutableStateOf<Long?>(null) }
    val ahead = trip.ahead
    val eta = moved?.let(Instant::ofEpochSecond) ?: known
    val gap = if (narrow) 10.dp else 16.dp
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(gap)) {
        Rest(gap) {
            if (!narrow) Words("Check call", 42)
            val button = if (narrow) 60.dp else 80.dp
            Choices(listOf(CallStatus.ON_SCHEDULE to "On schedule", CallStatus.DELAYED to "Delayed", CallStatus.PROBLEM to "Problem"), status, if (narrow) 1 else 3, button) { status = it }
            if (status == CallStatus.DELAYED) {
                Choices(REASONS.map { (label, word) -> word to if (narrow && word == "shipper_receiver") "Facility" else label }, reason, 3, if (narrow) 60.dp else 72.dp) { reason = it }
            }
            if (ahead != null) {
                val card = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.card).padding(if (narrow) 14.dp else 20.dp, 14.dp)
                val told: @Composable () -> Unit = {
                    Column {
                        Words("ETA ${ahead.place.ifBlank { ahead.name }}", 22, color = p.dim, weight = FontWeight.Bold)
                        Words(eta?.let { clock(it, ahead.timezone, now) } ?: "Not set", 44)
                        val margin = margin(eta?.let(ahead::lateBy))
                        if (margin != null) Words(margin.first, 22, color = margin.second, weight = FontWeight.Bold)
                    }
                }
                val steps: @Composable (Modifier) -> Unit = { each ->
                    STEPS.forEach { (label, by) ->
                        Press(label, { moved = moveEta(eta ?: now, by, now).epochSecond }, each, if (narrow) 64.dp else 88.dp, if (narrow) 17 else 25)
                    }
                }
                if (narrow) Column(card, Arrangement.spacedBy(10.dp)) {
                    told()
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { steps(Modifier.weight(1f)) }
                } else Row(card, Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    told()
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { steps(Modifier.width(124.dp)) }
                }
            }
        }
        // What the driver sees is what the office is told.
        Press(
            "Send", { send(status, reason, eta?.takeIf { it != ahead?.etaAt() }?.let { moveEta(it, 0, now) }) }, Modifier.fillMaxWidth(), if (narrow) 84.dp else 104.dp, 36,
            main = true, enabled = status != CallStatus.DELAYED || reason != null,
        )
    }
}

@Composable
internal fun <T> Choices(options: List<Pair<T, String>>, chosen: T?, across: Int, height: androidx.compose.ui.unit.Dp, pick: (T) -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(if (LocalNarrow.current) 8.dp else 14.dp)) {
        options.chunked(across).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(if (LocalNarrow.current) 8.dp else 16.dp)) {
                row.forEach { (value, label) ->
                    Press(label, { pick(value) }, Modifier.weight(1f), height, if (LocalNarrow.current && across > 1) 20 else 27, chosen = value == chosen)
                }
            }
        }
    }
