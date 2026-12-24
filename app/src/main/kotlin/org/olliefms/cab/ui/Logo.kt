package org.olliefms.cab.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.get
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.olliefms.cab.core.light

private class Mark(val picture: Bitmap, /** For one with nothing behind it: whether it is a light one. */ val light: Boolean?)

/** The company's logo. One that is see-through and too near the top line's own colour gets a plate behind it. */
@Composable
fun Logo(file: File, name: String, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val mark by produceState<Mark?>(null, file) { value = withContext(Dispatchers.IO) { read(file) } }
    mark?.let {
        val night = light(p.nav.toArgb()) < 0.18
        val plate = if (it.light == night || it.light == null) Modifier else Modifier.clip(RoundedCornerShape(8.dp)).background(p.onNav).padding(6.dp, 4.dp)
        Image(it.picture.asImageBitmap(), name, modifier.then(plate).heightIn(max = 44.dp).widthIn(max = 200.dp))
    }
}

private fun read(file: File): Mark? {
    val picture = BitmapFactory.decodeFile(file.path) ?: return null
    // A few hundred points across it tell enough.
    val points = (0 until SIDE * SIDE).map { picture[(it % SIDE) * (picture.width - 1) / (SIDE - 1), (it / SIDE) * (picture.height - 1) / (SIDE - 1)] }
    val drawn = points.filter { it ushr 24 > 127 }
    return Mark(picture, if (drawn.isEmpty() || drawn.size > points.size * 95 / 100) null else drawn.map(::light).average() > 0.4)
}

private const val SIDE = 24
