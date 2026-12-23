package org.olliefms.cab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.olliefms.cab.core.PairingLink

/**
 * Pairs the tablet to its truck.
 *
 * @param camera shows the camera and reads codes; null without one, or without leave to use it
 */
@Composable
fun PairScreen(busy: Boolean, problem: String?, camera: (@Composable (Modifier) -> Unit)?, pair: (PairingLink) -> Unit) {
    val p = LocalPalette.current
    val narrow = LocalNarrow.current
    var typing by rememberSaveable { mutableStateOf(false) }
    var server by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    val byHand = typing || camera == null
    val say: @Composable () -> Unit = {
        Words("Pair this tablet", if (narrow) 42 else 60, lines = 2)
        if (byHand) {
            Entry("Server", server, KeyboardType.Uri) { server = it }
            Entry("Code", code, KeyboardType.Ascii) { code = it }
            val link = PairingLink.typed(server, code)
            Press(if (busy) "Pairing" else "Pair", { link?.let(pair) }, Modifier.fillMaxWidth(), 96.dp, 34, main = true, enabled = link != null && !busy)
            if (camera != null) Press("Scan code", { typing = false }, Modifier.fillMaxWidth())
        } else {
            Words("Scan the code from OllieFMS, Settings, Truck tablets.", 26, color = p.dim, weight = FontWeight.SemiBold, lines = 3)
            Press("Enter code instead", { typing = true }, Modifier.fillMaxWidth())
        }
        if (problem != null) Words(problem, 26, color = p.warn, weight = FontWeight.Bold, lines = 3)
    }
    val frame = Modifier.clip(RoundedCornerShape(20.dp)).background(p.card).border(4.dp, p.go, RoundedCornerShape(20.dp))
    if (narrow || byHand) {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(if (narrow) 26.dp else 64.dp),
            Arrangement.spacedBy(20.dp),
        ) {
            if (!byHand) camera(Modifier.fillMaxWidth().height(340.dp).then(frame))
            say()
        }
    } else {
        Row(Modifier.fillMaxSize().padding(64.dp, 48.dp), Arrangement.spacedBy(64.dp), Alignment.CenterVertically) {
            camera(Modifier.weight(1f).height(560.dp).then(frame))
            Column(Modifier.weight(1f), Arrangement.spacedBy(28.dp)) { say() }
        }
    }
}

@Composable
private fun Entry(label: String, value: String, keyboard: KeyboardType, change: (String) -> Unit) {
    val p = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Words(label, 24, color = p.dim, weight = FontWeight.Bold)
        BasicTextField(
            value, change,
            Modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = LocalTextStyle.current.copy(fontSize = 34.sp),
            singleLine = true,
            cursorBrush = SolidColor(p.go),
            keyboardOptions = KeyboardOptions(
                capitalization = if (keyboard == KeyboardType.Uri) KeyboardCapitalization.None else KeyboardCapitalization.Characters,
                autoCorrectEnabled = false, keyboardType = keyboard, imeAction = ImeAction.Next,
            ),
            decorationBox = { field ->
                Box(
                    Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(14.dp)).background(p.card).border(2.dp, p.line, RoundedCornerShape(14.dp)).padding(horizontal = 20.dp),
                    Alignment.CenterStart,
                ) { field() }
            },
        )
    }
}
