package org.olliefms.cab.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.olliefms.cab.BuildConfig

private const val PRIVACY = "https://olliefms.org/privacy/cab"
private const val SOURCE = "https://github.com/olliefms/olliefms-cab"

/** Which version this is, its licence, and where its source and privacy policy are. [open] opens a web address. */
@Composable
fun AboutScreen(open: (String) -> Unit, close: () -> Unit) {
    var reading by rememberSaveable { mutableStateOf<String?>(null) }
    val p = LocalPalette.current
    val narrow = LocalNarrow.current
    BackHandler { if (reading == null) close() else reading = null }
    Column(Modifier.fillMaxSize().padding(if (narrow) 26.dp else 40.dp), Arrangement.spacedBy(18.dp)) {
        val file = reading
        if (file != null) {
            val context = LocalContext.current
            val text = remember(file) { context.assets.open(file).bufferedReader().readText().split("\n\n") }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(text) { Words(it, 18, weight = FontWeight.Normal, lines = Int.MAX_VALUE) }
            }
        } else Rest(14.dp) {
            Words("OllieFMS Cab ${BuildConfig.VERSION_NAME}", if (narrow) 34 else 48, lines = 2)
            Words(
                "© 2026 OG Holdings US, Inc. Free software under the GNU AGPL, version 3, with no warranty.",
                22, color = p.dim, weight = FontWeight.SemiBold, lines = 4,
            )
            val wide = Modifier.widthIn(max = 560.dp).fillMaxWidth()
            Press("Privacy", { open(PRIVACY) }, wide)
            Press("Source code", { open(SOURCE) }, wide)
            // Beside the buttons that open them: many truck tablets have no browser.
            Words(listOf(PRIVACY, SOURCE).joinToString("\n") { it.removePrefix("https://") }, 20, color = p.dim, weight = FontWeight.SemiBold, lines = 4)
            Press("License", { reading = "LICENSE.txt" }, wide)
            Press("Other licenses", { reading = "NOTICES.txt" }, wide)
        }
        Press("Close", { if (reading == null) close() else reading = null }, Modifier.widthIn(max = 560.dp).fillMaxWidth(), main = true)
    }
}
