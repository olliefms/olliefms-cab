package org.olliefms.cab.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.olliefms.cab.core.Action
import org.olliefms.cab.core.Changed
import org.olliefms.cab.core.TripNews
import org.olliefms.cab.core.shortName

/** What changed on a trip, the old beside the new, for each driver to say they know. In a [team] each button says whose it is. */
@Composable
fun NewsPage(news: TripNews, team: Boolean, doing: Doing, close: () -> Unit) {
    val narrow = LocalNarrow.current
    key(news) {
        // It can take the place of another under the finger, and nobody has read it by then.
        val shown = remember { SystemClock.uptimeMillis() }
        Column(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp)) {
            Rest(14.dp) {
                Words(news.title, if (narrow) 36 else 42, lines = 3)
                news.changes.forEach { Line(it, narrow) }
            }
            val size = if (narrow) 24 else 30
            val several = news.drivers.size > 1
            val known: @Composable (Modifier) -> Unit = { each ->
                news.drivers.forEach { driver ->
                    Press(if (team) "Got it, ${shortName(driver.name)}" else "Got it", {
                        if (SystemClock.uptimeMillis() - shown >= READ) doing.act(Action.Confirm(news.tripId, driver.id, news.version), "Confirmed")
                    }, each, if (narrow && several) 84.dp else 104.dp, if (several) size else 36, main = true)
                }
            }
            if (narrow && several) {
                known(Modifier.fillMaxWidth())
                Press("Close", close, Modifier.fillMaxWidth(), 60.dp, 24)
            } else Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                known(Modifier.weight(2f))
                Press("Close", close, Modifier.weight(1f), 104.dp, size)
            }
        }
    }
}

private const val READ = 800L

@Composable
private fun Line(change: Changed, narrow: Boolean) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.card).padding(18.dp, 14.dp), Arrangement.spacedBy(4.dp)) {
        Words(change.label, 22, color = p.dim, weight = FontWeight.Bold, lines = 3)
        val sides = listOfNotNull(change.was?.let { "Was" to it }, change.now?.let { "Now" to it })
        val side: @Composable (Pair<String, String>, Modifier) -> Unit = { (label, value), modifier ->
            val old = label == "Was"
            Row(modifier, Arrangement.spacedBy(12.dp), Alignment.Top) {
                // Added or removed says it all.
                if (sides.size > 1) Words(label, 24, color = p.dim, weight = FontWeight.Bold)
                Words(value, 26, Modifier.weight(1f), if (old && sides.size > 1) p.dim else p.ink, FontWeight.Bold, lines = Int.MAX_VALUE)
            }
        }
        if (narrow || sides.any { it.second.length > 60 }) sides.forEach { side(it, Modifier.fillMaxWidth()) }
        else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(24.dp)) { sides.forEach { side(it, Modifier.weight(1f)) } }
    }
}
