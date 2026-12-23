package org.olliefms.cab.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.ResponseBody
import org.olliefms.sdk.OllieApiException
import org.olliefms.sdk.OllieAuthException
import org.olliefms.sdk.OllieException
import org.olliefms.sdk.OllieNetworkException
import org.olliefms.sdk.models.PermitBook
import org.olliefms.sdk.models.PermitBookItemsItem

/** One file of a paper: an image, or a PDF of any number of sheets. */
data class PaperPage(val documentId: String, val page: Long) {
    internal val name = "$documentId-$page"
}

fun PermitBookItemsItem.pages(): List<PaperPage> = documents.flatMap { d -> (1..d.pages).map { PaperPage(d.id, it) } }

/** The pages of the permit book, kept to show at an inspection without signal. A page never changes on the server. */
internal class Papers(private val directory: File, private val now: () -> Instant) {
    // Pages that could not be had, by name: how often, and when to ask again. The server logs every time one is read.
    private val held = ConcurrentHashMap<String, Pair<Int, Instant>>()

    fun file(page: PaperPage): File? = File(directory, page.name).takeIf { SAFE.matches(page.name) && it.isFile }

    /** The pages to ask for now. */
    fun wanted(book: PermitBook): List<PaperPage> = book.items.flatMap { it.pages() }.distinct()
        .filter { SAFE.matches(it.name) && file(it) == null && held[it.name]?.second?.isAfter(now()) != true }

    /** Forgets the pages of papers no longer in the book. */
    suspend fun only(book: PermitBook?): Unit = withContext(Dispatchers.IO) {
        val listed = book?.items.orEmpty().flatMap { it.pages() }.map { it.name }.toSet()
        // One being fetched is kept by its page's name too.
        directory.listFiles().orEmpty().filter { it.name.removeSuffix(TEMP) !in listed }.forEach { it.delete() }
        held.keys.retainAll(listed)
    }

    /** False when nothing can be kept or asked for now, so the rest need not be tried. */
    suspend fun fetch(page: PaperPage, read: suspend () -> ResponseBody): Boolean = withContext(Dispatchers.IO) {
        if (!directory.isDirectory && !directory.mkdirs() || directory.usableSpace < ROOM) return@withContext false
        val temp = File(directory, page.name + TEMP)
        try {
            read().use { body ->
                temp.outputStream().use { out ->
                    val from = body.byteStream()
                    val part = ByteArray(64 * 1024)
                    var size = 0
                    // Enough to know the kind by; one read may give less.
                    while (size < KIND) size += from.read(part, size, part.size - size).takeIf { it > 0 } ?: break
                    if (!part.isPaper(size)) throw IOException("Not a paper")
                    while (size > 0) {
                        ensureActive()
                        out.write(part, 0, size)
                        size = from.read(part)
                    }
                    out.fd.sync()
                }
            }
            Files.move(temp.toPath(), File(directory, page.name).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            held.remove(page.name)
            true
        } catch (_: OllieNetworkException) {
            false
        } catch (_: OllieAuthException) {
            false
        } catch (e: OllieApiException) {
            hold(page)
            e.status != 401 && e.status != 429
        } catch (_: OllieException) {
            hold(page)
            true
        } catch (_: IOException) {
            temp.delete()
            hold(page)
            true
        }
    }

    private fun hold(page: PaperPage) {
        val tries = held[page.name]?.first ?: 0
        held[page.name] = tries + 1 to now().plusSeconds(WAITS[tries.coerceAtMost(WAITS.lastIndex)])
    }

    // The kinds of file the server takes, by their first bytes. A sign-in page from something in between is none.
    private fun ByteArray.isPaper(size: Int): Boolean {
        val start = String(this, 0, minOf(size, KIND), Charsets.ISO_8859_1)
        return listOf("%PDF-", "\u00ff\u00d8\u00ff", "\u0089PNG", "II*\u0000", "MM\u0000*").any(start::startsWith) ||
            start.startsWith("RIFF") && start.endsWith("WEBP") || start.startsWith("ftyp", 4)
    }

    private companion object {
        const val TEMP = ".tmp"
        const val KIND = 12
        const val ROOM = 50L * 1024 * 1024
        val WAITS = listOf(60L, 300, 900, 3_600)
        val SAFE = Regex("[A-Za-z0-9-]+")
    }
}

/** "No. 88213, TX OK, truck 1208", what tells one paper from another. */
fun PermitBookItemsItem.about(): String =
    listOfNotNull(number?.let { "No. $it" }, issuer, jurisdictions.joinToString(" "), holder.label).filter { it.isNotBlank() }.joinToString(", ")

/** "Expires Mar 4, 2027", or "Starts Feb 1, 2027" before its time, and whether to mind it. Null for one that always holds. */
fun PermitBookItemsItem.term(now: Instant, zone: ZoneId): Pair<String, Boolean>? {
    val today = now.atZone(zone).toLocalDate()
    val from = validFrom?.date()
    if (from != null && from > today) return "Starts ${DAY.format(from)}" to true
    val on = expiresOn?.date() ?: return null
    return "${if (on < today) "Expired" else "Expires"} ${DAY.format(on)}" to (on < today.plusDays(14))
}

private fun String.date() = runCatching { LocalDate.parse(this) }.getOrNull()

private val DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
