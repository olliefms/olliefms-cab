package org.olliefms.cab.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun Words(
    text: String,
    size: Int,
    modifier: Modifier = Modifier,
    color: Color = LocalPalette.current.ink,
    weight: FontWeight = FontWeight.ExtraBold,
    lines: Int = 1,
) = Text(
    text, modifier, color, fontSize = size.sp, fontWeight = weight, lineHeight = (size * 1.12).sp,
    maxLines = lines, overflow = TextOverflow.Ellipsis, style = LocalTextStyle.current,
)

/** One line in the middle of a button or a pill. Overpass sits a tenth of its size high in its line, which shows there. */
@Composable
fun Label(text: String, size: Int, color: Color, weight: FontWeight = FontWeight.ExtraBold) =
    Words(text, size, Modifier.offset(y = (size * 0.1f).dp), color, weight)

/** A label over what it names. */
@Composable
fun Fact(label: String, value: String, size: Int, modifier: Modifier = Modifier, color: Color = LocalPalette.current.ink, lines: Int = 1) =
    Column(modifier) {
        Words(label, (size * 0.42).toInt().coerceIn(22, 30), color = LocalPalette.current.dim, weight = FontWeight.Bold)
        Words(value, size, color = color, lines = lines)
    }

/** A button. [main] is the one thing to do on a screen; [chosen] marks the choice made among several. */
@Composable
fun Press(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 84.dp,
    size: Int = 28,
    main: Boolean = false,
    chosen: Boolean? = null,
    enabled: Boolean = true,
) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(16.dp)
    val (back, ink) = when {
        chosen == true -> p.ink to p.back
        main && !enabled -> p.card to p.dim
        main -> p.go to p.onGo
        else -> p.card to p.ink
    }
    Box(
        modifier.height(height).clip(shape).background(back)
            .then(if (main || chosen == true) Modifier else Modifier.border(BorderStroke(2.dp, p.edge), shape))
            .then(
                if (chosen == null) Modifier.clickable(enabled, role = Role.Button, onClick = onClick)
                else Modifier.selectable(chosen, enabled, Role.RadioButton, onClick = onClick),
            )
            .padding(horizontal = 4.dp),
        Alignment.Center,
    ) { Label(label, size, ink) }
}

/**
 * What stands above a screen's main button: it takes the room the button leaves.
 * When that is too little it scrolls, by a button large enough for a gloved hand.
 */
@Composable
fun ColumnScope.Rest(gap: Dp, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll), Arrangement.spacedBy(gap), content = content)
    // Not measured yet, it says the largest number there is.
    if (scroll.maxValue in 1 until Int.MAX_VALUE) {
        Press(
            if (scroll.canScrollForward) "More" else "Back up",
            { scope.launch { scroll.animateScrollTo(if (scroll.canScrollForward) scroll.value + scroll.viewportSize * 4 / 5 else 0) } },
            Modifier.fillMaxWidth(), 60.dp, 24,
        )
    }
}

/** Says what was done, with the way back beside it. */
@Composable
fun Notice(text: String, button: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.ink).padding(start = 22.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Words(text, 26, Modifier.weight(1f), p.back, FontWeight.Bold, lines = 3)
        Box(
            Modifier.height(72.dp).clip(RoundedCornerShape(10.dp)).border(2.dp, p.back, RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 28.dp),
            Alignment.Center,
        ) { Label(button, 26, p.back) }
    }
}

/** A line to type in, under its label. */
@Composable
fun Entry(label: String, value: String, keyboard: KeyboardType, change: (String) -> Unit) {
    val p = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Words(label, 24, color = p.dim, weight = FontWeight.Bold)
        BasicTextField(
            value, change,
            Modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = LocalTextStyle.current.copy(fontSize = 34.sp),
            singleLine = true,
            cursorBrush = SolidColor(p.mark),
            keyboardOptions = KeyboardOptions(
                capitalization = if (keyboard == KeyboardType.Uri) KeyboardCapitalization.None else KeyboardCapitalization.Characters,
                autoCorrectEnabled = false, keyboardType = keyboard, imeAction = ImeAction.Next,
            ),
            decorationBox = { field ->
                Box(
                    Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(14.dp)).background(p.card).border(2.dp, p.edge, RoundedCornerShape(14.dp)).padding(horizontal = 20.dp),
                    Alignment.CenterStart,
                ) { field() }
            },
        )
    }
}
