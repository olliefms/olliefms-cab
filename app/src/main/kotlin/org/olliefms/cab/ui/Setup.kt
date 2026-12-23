package org.olliefms.cab.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Something Android must be asked for before location can run by itself. */
enum class Need(val label: String, val why: String) {
    LOCATION("Location", "OllieFMS Cab sends this truck's location to your company, also while the app is closed or not in use."),
    ALWAYS("Location all the time", "Choose “Allow all the time”, so location starts again after the tablet restarts."),
    NOTIFICATIONS("Notifications", "Shows the next stop while another app is in front."),
    BATTERY("Run in the background", "Keeps Android from stopping location to save battery."),
}

/** One thing to allow at a time. Location itself is the only one that cannot be left for later. */
@Composable
fun SetupScreen(need: Need, allow: () -> Unit, later: () -> Unit) = Column(
    Modifier.fillMaxSize().padding(if (LocalNarrow.current) 26.dp else 64.dp),
    Arrangement.spacedBy(26.dp),
) {
    Words(need.label, if (LocalNarrow.current) 42 else 60, lines = 2)
    Words(need.why, 28, Modifier.widthIn(max = 860.dp), LocalPalette.current.dim, FontWeight.SemiBold, lines = 6)
    val wide = Modifier.widthIn(max = 560.dp).fillMaxWidth()
    Press("Allow", allow, wide, 104.dp, 36, main = true)
    if (need != Need.LOCATION) Press("Later", later, wide)
}
