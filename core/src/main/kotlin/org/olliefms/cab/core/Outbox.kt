package org.olliefms.cab.core

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.olliefms.sdk.OllieApi
import org.olliefms.sdk.OllieApiException
import org.olliefms.sdk.OllieAuthException
import org.olliefms.sdk.OllieException
import org.olliefms.sdk.OllieJson
import org.olliefms.sdk.Opt
import org.olliefms.sdk.RequestOptions
import org.olliefms.sdk.RetryPolicy
import org.olliefms.sdk.models.CheckCallCreate
import org.olliefms.sdk.models.HookTrailers
import org.olliefms.sdk.models.HookTrailersTrailersItem
import org.olliefms.sdk.models.HosHoursCreate
import org.olliefms.sdk.models.TripConfirm
import org.olliefms.sdk.models.TripStopPatch

/** A time as the server takes it: whole seconds, in UTC. It refuses fractions in a stop's times. */
fun Instant.stamp(): String = truncatedTo(ChronoUnit.SECONDS).toString()

/** Something the driver did, to be told to the server. It carries its own time, so it can go hours later. */
@Serializable
sealed interface Action {
    @Serializable
    @SerialName("arrive")
    data class Arrive(val tripId: String, val stopId: String, val at: String) : Action

    @Serializable
    @SerialName("depart")
    data class Depart(val tripId: String, val stopId: String, val at: String) : Action

    @Serializable
    @SerialName("check_call")
    data class CheckCall(val tripId: String, val call: CheckCallCreate) : Action

    @Serializable
    @SerialName("hook")
    data class Hook(val trailer: Trailer) : Action

    @Serializable
    @SerialName("drop")
    data class Drop(val trailer: Trailer, val facilityId: String?) : Action

    @Serializable
    @SerialName("hours")
    data class Hours(val hours: HosHoursCreate) : Action

    /** A driver knows of a trip's changes, up to the [version] they were shown. */
    @Serializable
    @SerialName("confirm")
    data class Confirm(val tripId: String, val driverId: String, val version: Long) : Action
}

@Serializable
data class Queued(
    /** Sent as the Idempotency-Key, so a send whose answer was lost is not done twice. */
    val key: String,
    val action: Action,
    /** Not sent before this, to leave time for Undo. */
    val sendAfter: Long,
    /** When the server first failed on it with a fault of its own. */
    val failingSince: Long? = null,
)

/** Why the server answers nobody in this company for now; null for any other error. */
fun OllieException.shut(): String? = when ((this as? OllieApiException)?.code ?: (this as? OllieAuthException)?.code) {
    "company-closed" -> "Company closed"
    "tenant-suspended" -> "Company suspended"
    else -> null
}

/** An action the server would not take, and what it said. */
@Serializable
data class Refused(val queued: Queued, val code: String? = null, val reason: String? = null)

// What must reach the server in order: actions that share this wait for each other.
private val Action.line: String
    get() = when (this) {
        is Action.Arrive -> tripId
        is Action.Depart -> tripId
        is Action.CheckCall -> tripId
        is Action.Hook, is Action.Drop -> "trailers"
        is Action.Hours -> "hours ${hours.driverId}"
        // Holds up no arrival.
        is Action.Confirm -> "confirm $tripId"
    }

/**
 * Keeps what the driver did until the server has it, in order, through restarts
 * and days without signal. One the server refuses is kept too, until dismissed.
 * One object, in one process, per [directory].
 */
class Outbox(
    private val directory: File,
    private val api: OllieApi,
    private val now: () -> Instant = Instant::now,
    private val undoMillis: Long = 8_000,
    /** Told of each action the server took, before it leaves the queue. */
    private val onSent: suspend (Queued) -> Unit = {},
) {
    private val files = Mutex()
    private val sending = Mutex()

    // The action being sent; written and read with `files` held.
    private var going: String? = null

    // Actions the server could not take just now, by key: how often, and when to ask again.
    private val held = ConcurrentHashMap<String, Pair<Int, Long>>()

    /** Keeps the actions, in order, on disk before it returns. */
    suspend fun add(vararg actions: Action): List<Queued> = locked {
        // Over every file, so that one set aside is never written over.
        var next = (directory.list().orEmpty().mapNotNull { it.substringBefore('.').toLongOrNull() }.maxOrNull() ?: 0) + 1
        val after = now().toEpochMilli() + undoMillis
        actions.map { action ->
            Queued(UUID.randomUUID().toString(), action, after).also { write(next++, it) }
        }
    }

    /** Takes back an action not sent yet. False when it has gone, or is going. */
    suspend fun undo(key: String): Boolean = locked {
        if (key == going) return@locked false
        val name = names().firstOrNull { read(it)?.key == key } ?: return@locked false
        File(directory, name).delete()
    }

    /** What is waiting, oldest first. */
    suspend fun waiting(): List<Queued> = locked { names().mapNotNull(::read) }

    /** What the server refused, oldest first, until [dismiss]ed. */
    suspend fun refused(): List<Refused> = locked { names(REFUSED).mapNotNull(::readRefused) }

    /** Counts the server's faults afresh: the days a company is closed are no days its server failed. */
    suspend fun forgive(): Unit = locked {
        for (name in names()) {
            val queued = read(name)?.takeIf { it.failingSince != null } ?: continue
            try {
                save(name, JSON.encodeToString(Queued.serializer(), queued.copy(failingSince = null)))
            } catch (_: IOException) {
                return@locked // A full disk: the next turn tries again.
            }
        }
    }

    suspend fun dismiss(key: String): Unit = locked {
        names(REFUSED).filter { readRefused(it)?.queued?.key == key }.forEach { File(directory, it).delete() }
    }

    /**
     * Sends what is due, oldest first. Throws what stopped it, with everything not
     * sent kept. One the server refuses is set aside, and one it cannot take now
     * waits longer each time, holding up only its own trip, trailers or hours.
     */
    suspend fun flush() = sending.withLock {
        var trouble: OllieApiException? = null
        while (true) {
            val (name, queued) = locked { due() } ?: break
            try {
                try {
                    send(queued)
                    onSent(queued)
                } catch (e: OllieApiException) {
                    when {
                        // It works again once the company is opened again, and nothing may be lost until then.
                        e.shut() != null -> throw e
                        // The server took it before, and what it asks of a repeat has changed since.
                        e.code == "idempotency-mismatch" -> onSent(queued)
                        e.isFinal() || e.isFault() && lasting(queued) -> locked {
                            save(name.substringBefore('.') + REFUSED, JSON.encodeToString(Refused.serializer(), Refused(queued, e.code, e.reason())))
                        }
                        // Not from the server itself, or it no longer knows this tablet: the rest would fare the same.
                        e.type == null || e.status == 401 -> throw e
                        else -> {
                            hold(queued, e)
                            if (e.isFault() && queued.failingSince == null) {
                                locked { save(name, JSON.encodeToString(Queued.serializer(), queued.copy(failingSince = now().toEpochMilli()))) }
                            }
                            trouble = trouble ?: e
                            continue
                        }
                    }
                }
                locked { File(directory, name).delete() }
                held.remove(queued.key)
            } finally {
                withContext(NonCancellable) { locked { going = null } }
            }
        }
        trouble?.let { throw it }
    }

    private fun hold(queued: Queued, e: OllieApiException) {
        val tries = (held[queued.key]?.first ?: 0) + 1
        val wait = maxOf(e.retryAfterMillis ?: 0, HOLD_MILLIS shl tries.coerceAtMost(5)).coerceAtMost(MAX_HOLD_MILLIS)
        held[queued.key] = tries to now().toEpochMilli() + wait
    }

    // A fault in the server that a day has not mended is not going to be.
    private fun lasting(queued: Queued) = queued.failingSince?.let { now().toEpochMilli() - it > 86_400_000 } == true

    // The detail of a refused field is only that some field is wrong. What follows "give" is for programs.
    private fun OllieApiException.reason() = fields.firstOrNull()?.message?.substringBefore(": give ") ?: detail ?: title

    private fun OllieApiException.isFault() = status == 500 && type != null

    // The oldest action whose time has come and that no earlier one of its line holds up, marked as going.
    private fun due(): Pair<String, Queued>? {
        val behind = mutableSetOf<String>()
        for (name in names()) {
            val queued = read(name)
            if (queued == null) {
                // Not readable: written by a newer version, or a damaged disk. Set aside, not lost.
                File(directory, name).renameTo(File(directory, "$name.bad"))
                continue
            }
            if (wait(queued) > 0 || queued.action.line in behind) {
                behind += queued.action.line
                continue
            }
            going = queued.key
            return name to queued
        }
        return null
    }

    // Milliseconds until it may go. A clock set back must not hold an action for hours.
    private fun wait(queued: Queued): Long {
        val undo = (queued.sendAfter - now().toEpochMilli()).takeIf { it in 1..undoMillis } ?: 0
        val hold = held[queued.key]?.let { it.second - now().toEpochMilli() }?.takeIf { it in 1..MAX_HOLD_MILLIS } ?: 0
        return maxOf(undo, hold)
    }

    /** Milliseconds until there may be something to send; null with nothing waiting. */
    suspend fun nextIn(): Long? = locked { names().mapNotNull(::read).distinctBy { it.action.line }.minOfOrNull(::wait) }

    private suspend fun send(queued: Queued) {
        val options = RequestOptions(idempotencyKey = queued.key, retry = RetryPolicy.NONE)
        when (val a = queued.action) {
            is Action.Arrive -> api.trips.updateStop(a.tripId, a.stopId, TripStopPatch(actualArrival = Opt.Value(a.at)), options)
            is Action.Depart -> api.trips.updateStop(a.tripId, a.stopId, TripStopPatch(actualDeparture = Opt.Value(a.at)), options)
            is Action.CheckCall -> api.checkCalls.create(a.tripId, a.call, options)
            is Action.Hook, is Action.Drop -> {
                // The server takes the whole set. Starting from the one it has now keeps what the office changed meanwhile.
                val on = api.me.equipment(RequestOptions(retry = RetryPolicy.NONE)).trailers.map(Trailer::of)
                val after = on.with(a)
                if (after != on) api.me.hookTrailers(HookTrailers(after.map { OllieJson.decodeFromJsonElement(HookTrailersTrailersItem.serializer(), it.ref) }, (a as? Action.Drop)?.facilityId), options)
            }
            is Action.Hours -> api.hos.hours.create(a.hours, options)
            is Action.Confirm -> api.me.confirmTrip(a.tripId, TripConfirm(a.version, a.driverId), RequestOptions(retry = RetryPolicy.NONE))
        }
    }

    // Whether asking again would get the same answer. An error page from something
    // in between (a truck stop's Wi-Fi) has no problem type and says nothing about the action.
    private fun OllieApiException.isFinal(): Boolean =
        status in 400..499 && status !in setOf(401, 408, 425, 429) && type != null && code != "idempotency-in-progress"

    private fun names(ending: String = WAITING): List<String> =
        directory.list { _, name -> NAME.matches(name) && name.endsWith(ending) }.orEmpty().sorted()

    private fun readRefused(name: String): Refused? =
        runCatching { JSON.decodeFromString(Refused.serializer(), File(directory, name).readText()) }.getOrNull()

    private fun read(name: String): Queued? =
        runCatching { JSON.decodeFromString(Queued.serializer(), File(directory, name).readText()) }.getOrNull()

    private fun write(number: Long, queued: Queued) =
        save(number.toString().padStart(12, '0') + WAITING, JSON.encodeToString(Queued.serializer(), queued))

    private fun save(name: String, text: String) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot make $directory")
        val temp = File(directory, "$name.tmp")
        temp.outputStream().use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        Files.move(temp.toPath(), File(directory, name).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        // Not every system can sync a folder: there a power cut may lose the newest action.
        runCatching { FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) } }
    }

    private suspend fun <T> locked(run: () -> T): T = withContext(Dispatchers.IO) { files.withLock { run() } }

    private companion object {
        const val WAITING = ".json"
        const val REFUSED = ".refused"
        const val HOLD_MILLIS = 9_000L
        const val MAX_HOLD_MILLIS = 600_000L
        val NAME = Regex("""\d{12}\.(json|refused)""")
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
