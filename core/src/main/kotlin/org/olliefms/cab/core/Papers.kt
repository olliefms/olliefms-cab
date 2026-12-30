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
import org.olliefms.sdk.models.PermitBookItemsItemDocumentsItem
import org.olliefms.sdk.models.PermitBookItemsItemHolder
import org.olliefms.sdk.models.PermitBookLease

/** One file of a paper: an image, or a PDF of any number of sheets. */
data class PaperPage(val documentId: String, val page: Long) {
    internal val name = "$documentId-$page"
}

/** Every paper to show: the lease to a carrier first, since an inspection asks whose authority the truck runs under. */
fun PermitBook.papers(): List<PermitBookItemsItem> = listOfNotNull(lease?.paper()) + items

private fun PermitBookLease.paper(): PermitBookItemsItem {
    val who = listOfNotNull(carrier.legalName?.ifBlank { null } ?: carrier.name, carrier.dotNumber?.let { "USDOT $it" }, carrier.mcNumber?.let { "MC $it" }, number?.let { "No. $it" })
    return PermitBookItemsItem(
        id = id, kind = "lease", type = "lease", label = "Lease", number = null, issuer = null, jurisdictions = emptyList(),
        holder = PermitBookItemsItemHolder("carrier", carrier.id, who.joinToString(", ")), tripId = null,
        // The server sends a lease only once it has started, by the company's own day.
        validFrom = null, expiresOn = endsOn,
        // The statement is what an inspection asks for; the agreement may show pay.
        status = "active", documents = documents.sortedBy { it.type != "lease_statement" }.map { PermitBookItemsItemDocumentsItem(it.id, it.type, it.pages) },
    )
}

internal fun PermitBook.pages(): List<PaperPage> = papers().flatMap { it.pages() }.distinct()

fun PermitBookItemsItem.pages(): List<PaperPage> = documents.flatMap { d -> (1..d.pages).map { PaperPage(d.id, it) } }

/** Files kept to show without signal: the pages of the permit book, and the company's logo. None ever changes on the server. */
internal class Kept(private val directory: File, private val now: () -> Instant) {
    // Files that could not be had, by name: how often, and when to ask again. The server logs every time one is read.
    private val held = ConcurrentHashMap<String, Pair<Int, Instant>>()

    fun file(name: String): File? = File(directory, name).takeIf { SAFE.matches(name) && it.isFile }

    /** Whether to ask for it now. */
    fun wants(name: String): Boolean = SAFE.matches(name) && file(name) == null && held[name]?.second?.isAfter(now()) != true

    /** Forgets all but these. */
    suspend fun only(listed: Set<String>): Unit = withContext(Dispatchers.IO) {
        // One being fetched is kept by its own name too.
        directory.listFiles().orEmpty().filter { it.name.removeSuffix(TEMP) !in listed }.forEach { it.delete() }
        held.keys.retainAll(listed)
    }

    /** False when nothing can be kept or asked for now, so the rest need not be tried. */
    suspend fun fetch(name: String, read: suspend () -> ResponseBody): Boolean = withContext(Dispatchers.IO) {
        if (!directory.isDirectory && !directory.mkdirs() || directory.usableSpace < ROOM) return@withContext false
        val temp = File(directory, name + TEMP)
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
            Files.move(temp.toPath(), File(directory, name).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            held.remove(name)
            true
        } catch (_: OllieNetworkException) {
            false
        } catch (_: OllieAuthException) {
            false
        } catch (e: OllieApiException) {
            val shut = e.shut() != null
            if (!shut) hold(name)
            !shut && e.status != 401 && e.status != 429
        } catch (_: OllieException) {
            hold(name)
            true
        } catch (_: IOException) {
            temp.delete()
            hold(name)
            true
        }
    }

    private fun hold(name: String) {
        val tries = held[name]?.first ?: 0
        held[name] = tries + 1 to now().plusSeconds(WAITS[tries.coerceAtMost(WAITS.lastIndex)])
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
        val SAFE = Regex("[A-Za-z0-9-]+(\\.[a-z]{3,4})?")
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
