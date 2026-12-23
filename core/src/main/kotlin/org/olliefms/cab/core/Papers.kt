package org.olliefms.cab.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import org.olliefms.sdk.OllieApiException
import org.olliefms.sdk.models.PermitBook
import org.olliefms.sdk.models.PermitBookItemsItem

/** One file of a paper: an image, or a PDF of any number of sheets. */
data class PaperPage(val documentId: String, val page: Long) {
    internal val name = "$documentId-$page"
}

fun PermitBookItemsItem.pages(): List<PaperPage> = documents.flatMap { d -> (1..d.pages).map { PaperPage(d.id, it) } }

/** The pages of the permit book, kept to show at an inspection without signal. A page never changes on the server. */
internal class Papers(private val directory: File) {
    // Refused by the server: not asked for again until the book is read anew.
    private val refused = ConcurrentHashMap.newKeySet<String>()

    fun file(page: PaperPage): File? = File(directory, page.name).takeIf { SAFE.matches(page.name) && it.isFile }

    fun missing(book: PermitBook): List<PaperPage> =
        book.items.flatMap { it.pages() }.distinct().filter { SAFE.matches(it.name) && it.name !in refused && file(it) == null }

    /** Forgets the pages of papers no longer in the book. */
    suspend fun only(book: PermitBook?): Unit = withContext(Dispatchers.IO) {
        refused.clear()
        val listed = book?.items.orEmpty().flatMap { it.pages() }.map { it.name }.toSet()
        directory.listFiles().orEmpty().filter { it.name !in listed }.forEach { it.delete() }
    }

    suspend fun fetch(page: PaperPage, read: suspend () -> ResponseBody): Unit = withContext(Dispatchers.IO) {
        try {
            read().use { body ->
                if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot make $directory")
                val temp = File(directory, "${page.name}.tmp")
                temp.outputStream().use {
                    body.byteStream().copyTo(it)
                    it.fd.sync()
                }
                Files.move(temp.toPath(), File(directory, page.name).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: OllieApiException) {
            if (e.status !in 400..499 || e.status in setOf(401, 408, 429)) throw e
            refused += page.name
        }
    }

    private companion object {
        val SAFE = Regex("[A-Za-z0-9-]+")
    }
}

/** "No. 88213, TX OK, truck 1208", what tells one paper from another. */
fun PermitBookItemsItem.about(): String =
    listOfNotNull(number?.let { "No. $it" }, issuer, jurisdictions.joinToString(" "), holder.label).filter { it.isNotBlank() }.joinToString(", ")

/** "Expires Mar 4, 2027", and whether that is near or past. Null for one that does not run out. */
fun PermitBookItemsItem.expiry(now: Instant, zone: ZoneId): Pair<String, Boolean>? {
    val on = expiresOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
    val left = ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), on)
    return "${if (left < 0) "Expired" else "Expires"} ${DAY.format(on)}" to (left < 14)
}

private val DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
