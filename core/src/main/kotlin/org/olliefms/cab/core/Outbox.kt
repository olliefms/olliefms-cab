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
import org.olliefms.sdk.Opt
import org.olliefms.sdk.RequestOptions
import org.olliefms.sdk.RetryPolicy
import org.olliefms.sdk.models.CheckCallCreate
import org.olliefms.sdk.models.HookTrailers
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
    @SerialName("trailers")
    data class Trailers(val hook: HookTrailers) : Action
}

@Serializable
data class Queued(
    /** Sent as the Idempotency-Key, so a send whose answer was lost is not done twice. */
    val key: String,
    val action: Action,
    /** Not sent before this, to leave time for Undo. */
    val sendAfter: Long,
)

/** An action the server would not take, and what it said. */
data class Refused(val queued: Queued, val reason: OllieApiException)

/**
 * Keeps what the driver did until the server has it, in order, through restarts
 * and days without signal. One object, in one process, per [directory].
 */
class Outbox(
    private val directory: File,
    private val api: OllieApi,
    private val now: () -> Instant = Instant::now,
    private val undoMillis: Long = 8_000,
    private val onRefused: suspend (Refused) -> Unit = {},
    /** Told of each action the server took, before it leaves the queue. */
    private val onSent: suspend (Queued) -> Unit = {},
) {
    private val files = Mutex()
    private val sending = Mutex()

    // The action being sent; written and read with `files` held.
    private var going: String? = null

    /** Keeps the actions, in order, on disk before it returns. */
    suspend fun add(vararg actions: Action): List<Queued> = locked {
        var next = (names().lastOrNull()?.substringBefore('.')?.toLong() ?: 0) + 1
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

    /**
     * Sends what is due, oldest first. Throws what stopped it, with that action and
     * those after it kept. One the server refuses is dropped and told to
     * `onRefused`, so that it does not hold up the rest.
     */
    suspend fun flush() = sending.withLock {
        while (true) {
            val (name, queued) = locked { due() } ?: return@withLock
            try {
                try {
                    send(queued)
                    onSent(queued)
                } catch (e: OllieApiException) {
                    when {
                        // The server took it before, and what it asks of a repeat has changed since.
                        e.code == "idempotency-mismatch" -> onSent(queued)
                        e.isFinal() -> onRefused(Refused(queued, e))
                        else -> throw e
                    }
                }
                locked { File(directory, name).delete() }
            } finally {
                withContext(NonCancellable) { locked { going = null } }
            }
        }
    }

    // The oldest action, if its time has come, marked as going.
    private fun due(): Pair<String, Queued>? {
        for (name in names()) {
            val queued = read(name)
            if (queued == null) {
                // Not readable: written by a newer version, or a damaged disk. Set aside, not lost.
                File(directory, name).renameTo(File(directory, "$name.bad"))
                continue
            }
            // A clock set back must not hold an action for hours.
            if (queued.sendAfter - now().toEpochMilli() in 1..undoMillis) return null
            going = queued.key
            return name to queued
        }
        return null
    }

    private suspend fun send(queued: Queued) {
        val options = RequestOptions(idempotencyKey = queued.key, retry = RetryPolicy.NONE)
        when (val a = queued.action) {
            is Action.Arrive -> api.trips.updateStop(a.tripId, a.stopId, TripStopPatch(actualArrival = Opt.Value(a.at)), options)
            is Action.Depart -> api.trips.updateStop(a.tripId, a.stopId, TripStopPatch(actualDeparture = Opt.Value(a.at)), options)
            is Action.CheckCall -> api.checkCalls.create(a.tripId, a.call, options)
            is Action.Trailers -> api.me.hookTrailers(a.hook, options)
        }
    }

    // Whether asking again would get the same answer. An error page from something
    // in between (a truck stop's Wi-Fi) has no problem type and says nothing about the action.
    private fun OllieApiException.isFinal(): Boolean =
        status in 400..499 && status !in setOf(401, 408, 425, 429) && type != null && code != "idempotency-in-progress"

    private fun names(): List<String> =
        directory.list { _, name -> NAME.matches(name) }.orEmpty().sorted()

    private fun read(name: String): Queued? =
        runCatching { JSON.decodeFromString(Queued.serializer(), File(directory, name).readText()) }.getOrNull()

    private fun write(number: Long, queued: Queued) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot make $directory")
        val name = number.toString().padStart(12, '0') + ".json"
        val temp = File(directory, "$name.tmp")
        temp.outputStream().use {
            it.write(JSON.encodeToString(Queued.serializer(), queued).toByteArray())
            it.fd.sync()
        }
        Files.move(temp.toPath(), File(directory, name).toPath(), StandardCopyOption.ATOMIC_MOVE)
        // Not every system can sync a folder: there a power cut may lose the newest action.
        runCatching { FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) } }
    }

    private suspend fun <T> locked(run: () -> T): T = withContext(Dispatchers.IO) { files.withLock { run() } }

    private companion object {
        val NAME = Regex("""\d{12}\.json""")
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
