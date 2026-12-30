package org.olliefms.cab.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.olliefms.cab.core.CabState
import org.olliefms.cab.core.about
import org.olliefms.cab.core.pages
import org.olliefms.cab.core.papers
import org.olliefms.cab.core.term
import org.olliefms.sdk.models.PermitBookItemsItem

/** The papers an inspection asks for: what is missing, then each one, to open. */
@Composable
internal fun PapersPage(state: CabState, now: Instant, doing: Doing) {
    val p = LocalPalette.current
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val book = state.book ?: return Words(state.shut ?: if (state.online) "Loading" else "No signal", 42)
    val papers = book.papers()
    papers.firstOrNull { it.id == open }?.let { return Paper(it, state, doing) { open = null } }
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(14.dp)) {
        Rest(14.dp) {
            if (papers.isEmpty() && book.missing.isEmpty()) Words("No permits", 42)
            book.missing.forEach { Words("Not on file: ${it.label}, ${it.holder.label}", 24, color = p.warn, weight = FontWeight.Bold, lines = 2) }
            papers.forEach { item ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.card)
                        .clickable(role = Role.Button) { open = item.id }.padding(20.dp, 14.dp),
                ) {
                    Words(item.label, 30, lines = 2)
                    Words(item.about(), 22, color = p.dim, weight = FontWeight.Bold, lines = 3)
                    item.term(now, ZoneId.systemDefault())?.let { (text, soon) -> Words(text, 22, color = if (soon) p.warn else p.dim, weight = FontWeight.Bold) }
                }
            }
        }
    }
}

// One sheet of a kept file; a picture has one.
internal data class Sheet(val file: File, val index: Int)

@Composable
private fun Paper(item: PermitBookItemsItem, state: CabState, doing: Doing, close: () -> Unit) {
    val p = LocalPalette.current
    val narrow = LocalNarrow.current
    var large by rememberSaveable { mutableStateOf(false) }
    BackHandler(onBack = close)
    val pages = item.pages()
    // Again when another page has been kept, or the office changed the paper.
    val sheets by produceState<List<Sheet>?>(null, pages, state.papersMissing) {
        value = withContext(Dispatchers.IO) { pages.mapNotNull(doing::paper).flatMap(::sheets) }
    }
    val absent = pages.count { doing.paper(it) == null }
    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(14.dp)) {
        Words(item.label, if (narrow) 28 else 34, lines = 2)
        if (pages.isEmpty()) Words(listOf(item.about(), "No copy on file").joinToString("\n"), 26, color = p.dim, weight = FontWeight.Bold, lines = 8)
        else if (absent > 0) {
            val some = if (absent == 1) "1 page" else "$absent pages"
            val why = if (!state.online) "No signal to load $some" else if (state.papersMissing > 0 && state.shut == null) "Loading $some" else "Can't load $some"
            Words(why, 24, color = p.warn, weight = FontWeight.Bold, lines = 2)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = if (large) maxWidth * 2 else maxWidth
            LazyColumn(Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).width(wide), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(sheets.orEmpty()) { Picture(it, Modifier.width(wide)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Press("Back", close, Modifier.weight(1f))
            if (pages.isNotEmpty()) Press(if (large) "Smaller" else "Larger", { large = !large }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Picture(sheet: Sheet, modifier: Modifier) {
    val p = LocalPalette.current
    val read by produceState<Result<Bitmap>?>(null, sheet) { value = withContext(DRAWING) { draw(sheet) } }
    val bitmap = read?.getOrNull()
    when {
        bitmap != null -> Image(bitmap.asImageBitmap(), "Page ${sheet.index + 1}", modifier, contentScale = ContentScale.FillWidth)
        read != null -> Words("This page can't be shown here", 24, color = p.warn, weight = FontWeight.Bold, lines = 2)
        // As tall as a page, or every page would be read at once.
        else -> Spacer(modifier.height(600.dp))
    }
}

private fun File.isPdf(): Boolean = inputStream().use { s -> ByteArray(5).let { s.read(it) == 5 && it.decodeToString() == "%PDF-" } }

internal fun sheets(file: File): List<Sheet> = try {
    if (file.isPdf()) pdf(file) { r -> List(r.pageCount) { Sheet(file, it) } } else listOf(Sheet(file, 0))
} catch (_: IOException) {
    listOf(Sheet(file, 0))
} catch (_: SecurityException) {
    // Behind a password.
    listOf(Sheet(file, 0))
}

private fun <T> pdf(file: File, use: (PdfRenderer) -> T): T =
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { PdfRenderer(it).use(use) }

internal fun draw(sheet: Sheet): Result<Bitmap> = runCatching {
    if (sheet.file.isPdf()) pdf(sheet.file) { r ->
        r.openPage(sheet.index).use { page ->
            val height = (WIDTH.toLong() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(1, WIDTH * 4)
            createBitmap(WIDTH, height).also {
                it.eraseColor(Color.WHITE)
                page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    } else ImageDecoder.decodeBitmap(ImageDecoder.createSource(sheet.file)) { decoder, info, _ ->
        // A phone's photo is far larger than any tablet's screen.
        val times = maxOf(info.size.width, info.size.height) / (WIDTH * 1.5)
        if (times > 1) decoder.setTargetSize((info.size.width / times).toInt().coerceAtLeast(1), (info.size.height / times).toInt().coerceAtLeast(1))
    }
}

// One at a time: a page takes tens of megabytes, and flinging through a long PDF asks for many. Those passed by are skipped.
private val DRAWING = Dispatchers.IO.limitedParallelism(1)

// Enough to read fine print at the larger size.
private const val WIDTH = 1_800
