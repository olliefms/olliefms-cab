package org.olliefms.cab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.Action
import org.olliefms.cab.core.Trailer
import org.olliefms.cab.core.drop
import org.olliefms.sdk.models.AvailableTrailer

private val TYPES = listOf(
    "dry_van" to "Dry van", "reefer" to "Reefer", "flatbed" to "Flatbed", "step_deck" to "Step deck",
    "container_chassis" to "Chassis", "other" to "Other",
)

/** What is on the truck, to drop, and what stands free, to hook. */
@Composable
internal fun TrailerPage(state: CabState, doing: Doing) {
    val on = state.trailers
    val once = rememberOnce()
    // With a trailer on, most drivers want to drop it; doubles are asked for.
    var adding by rememberSaveable(on.size) { mutableStateOf(on.isEmpty()) }
    Column(Modifier.fillMaxSize().imePadding(), Arrangement.spacedBy(16.dp)) {
        Rest(16.dp) {
            if (on.isEmpty()) Words("Bobtail", 42)
            on.forEach { t ->
                Line(t.unit, t.type?.type(), "Drop") { once { doing.act(drop(t, state.now), "${t.unit} dropped") } }
            }
            when {
                adding && on.size < Trailer.MOST -> Find(state, doing)
                on.size < Trailer.MOST -> Press("Add trailer", { adding = true }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Find(state: CabState, doing: Doing) {
    val p = LocalPalette.current
    var unit by rememberSaveable { mutableStateOf("") }
    // Null without an answer from the server.
    var found by remember { mutableStateOf<List<AvailableTrailer>?>(emptyList()) }
    var asked by remember { mutableStateOf<String?>(null) }
    val number = unit.trim()
    LaunchedEffect(number, state.online, state.shut) {
        if (number.isNotEmpty()) delay(400)
        while (true) {
            found = doing.findTrailers(number)
            asked = number
            if (found != null || state.shut != null) break
            delay(15_000)
        }
    }
    var new by rememberSaveable(number) { mutableStateOf(false) }
    val once = rememberOnce()
    val hook: (Trailer) -> Unit = { once { doing.act(Action.Hook(it), "${it.unit} hooked") } }
    Entry("Trailer number", unit, KeyboardType.Ascii) { unit = it.take(40) }
    val here = state.now?.takeIf { it.arrived }?.current?.facility?.id
    val taken = state.trailers.map { it.ref }
    val free = found.orEmpty().filter { Trailer.of(it).ref !in taken }.sortedByDescending { here != null && it.droppedFacilityId == here }
    free.forEach { t ->
        val about = listOfNotNull(t.type.type(), t.ownerName, "here".takeIf { here != null && t.droppedFacilityId == here }).joinToString(", ")
        Line(t.unitNumber, about, "Hook") { hook(Trailer.of(t)) }
    }
    if (asked != number) return
    if (found == null) Words(state.shut ?: if (state.online) "Can't search now" else "No signal", 24, color = p.warn, weight = FontWeight.Bold)
    if (number.isEmpty()) return
    val shown = (free.map { it.unitNumber } + state.trailers.map { it.unit }).any { it.equals(number, ignoreCase = true) }
    // Not standing free, it may still be recorded: on another truck, or out of service. Its number alone finds
    // it, and the server says so when nobody has recorded it. Two owners may each have one of the same number.
    if (new) New(number, hook) else {
        if (!shown) Press("Hook $number", { hook(Trailer.numbered(number)) }, Modifier.fillMaxWidth())
        Press("Add as a new trailer", { new = true }, Modifier.fillMaxWidth(), 72.dp, 24)
    }
}

/** One nobody has recorded: the server asks whose it is and what it is. */
@Composable
private fun New(number: String, hook: (Trailer) -> Unit) {
    var owner by rememberSaveable { mutableStateOf("") }
    var whose by rememberSaveable { mutableStateOf<String?>(null) }
    var type by rememberSaveable { mutableStateOf<String?>(null) }
    Words("New trailer $number", 30)
    Entry("Owner", owner, KeyboardType.Text) { owner = it.take(200) }
    Choices(listOf("carrier" to "Carrier", "customer" to "Customer", "other" to "Other"), whose, 3, 64.dp) { whose = it }
    Choices(TYPES, type, 3, 64.dp) { type = it }
    Press(
        "Hook $number", { hook(Trailer.new(number, owner.trim(), whose ?: return@Press, type ?: return@Press)) }, Modifier.fillMaxWidth(), 96.dp, 32,
        main = true, enabled = owner.isNotBlank() && whose != null && type != null,
    )
}

@Composable
private fun Line(unit: String, about: String?, button: String, press: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.card).padding(20.dp, 14.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Words(unit, 36)
            if (!about.isNullOrBlank()) Words(about, 22, color = p.dim, weight = FontWeight.Bold, lines = 2)
        }
        Press(button, press, Modifier.width(if (LocalNarrow.current) 120.dp else 200.dp), 80.dp, 28)
    }
}

private fun String.type() = replace('_', ' ').replaceFirstChar { it.uppercase() }
