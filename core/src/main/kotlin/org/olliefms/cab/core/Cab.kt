package org.olliefms.cab.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import org.olliefms.sdk.OllieApiException
import org.olliefms.sdk.OllieAuthException
import org.olliefms.sdk.OllieClient
import org.olliefms.sdk.OllieException
import org.olliefms.sdk.OllieJson
import org.olliefms.sdk.OllieResponseException
import org.olliefms.sdk.OllieTimeoutException
import org.olliefms.sdk.Opt
import org.olliefms.sdk.RequestOptions
import org.olliefms.sdk.RetryPolicy
import org.olliefms.sdk.auth.DeviceCredential
import org.olliefms.sdk.auth.TokenProvider
import org.olliefms.sdk.models.AvailableTrailer
import org.olliefms.sdk.models.HosPlanWarningsItemCodeValues
import org.olliefms.sdk.models.PermitBook
import org.olliefms.sdk.models.TabletHealth
import org.olliefms.sdk.models.TabletVersions
import org.olliefms.sdk.models.Trip
import org.olliefms.sdk.models.TripStop
import org.olliefms.sdk.models.TripTipsItemsItem
import org.olliefms.sdk.models.TripToConfirm
import org.olliefms.sdk.orNull
import org.olliefms.sdk.positions.FilePositionQueue
import org.olliefms.sdk.positions.PositionReporter

/** What the screens show. */
data class CabState(
    val self: TabletSelf = TabletSelf(),
    /** The trips with what the driver did already in them, sent or not. */
    val trips: List<Trip> = emptyList(),
    /** Actions not sent yet. */
    val waiting: Int = 0,
    /** Whether the server answered last time. */
    val online: Boolean = true,
    /** The office took this tablet off its truck: it must be paired again. */
    val removed: Boolean = false,
    /** What to say when the company is closed or suspended: the tablet stays paired and keeps all it has to send. */
    val shut: String? = null,
    /** The oldest action the server would not take and nobody has dismissed. */
    val refused: Refused? = null,
    val miles: Miles? = null,
    val estimate: Estimate? = null,
    /** On the truck, front to back, with changes not sent yet. */
    val trailers: List<Trailer> = emptyList(),
    /** For each seated driver. */
    val hours: List<HoursLeft> = emptyList(),
    val tips: List<TripTipsItemsItem> = emptyList(),
    /** What changed on the truck's trips, for each driver who has not said they know. */
    val unconfirmed: List<TripToConfirm> = emptyList(),
    /** The papers to carry; null until read. */
    val book: PermitBook? = null,
    /** Pages of them still to come; not those that could not be had just now. */
    val papersMissing: Int = 0,
    /** The company's logo, once it is on the tablet. */
    val logo: File? = null,
) {
    val now: TripNow? get() = TripNow.of(trips)

    internal val answered: Boolean get() = online && !removed && shut == null

    /** "162 mi left", or "1.4 mi left" when close; null when it is not known or too old to trust. */
    fun milesTo(stop: TripStop, now: Instant): String? = left(stop, now)?.let { "$it mi left" }

    /** The same by itself: "1,761", or "1.4" when close. */
    fun milesLeft(stop: TripStop, now: Instant): String? = left(stop, now)?.let { if (it is Long) "%,d".format(Locale.US, it) else "$it" }

    private fun left(stop: TripStop, now: Instant): Number? =
        miles?.takeIf { it.stopId == stop.id && Duration.between(it.at, now) < MILES_LAST }
            ?.let { if (it.miles < 9.95) (it.miles * 10).roundToLong() / 10.0 else it.miles.roundToLong() }

    /** What drivers say of the stop, hazards first. */
    fun tipsAt(stop: TripStop, now: Instant): List<Tip> = tips.filter { stop.id in it.stopIds }.flatMap { it.tips }.map { it.shown(now) }

    private companion object {
        // A parked truck sends a point every 5 minutes.
        val MILES_LAST: Duration = Duration.ofMinutes(10)
    }
}

/**
 * A paired tablet: what it knows, what it has still to send, and its location.
 * Everything is kept under [directory], which is this pairing's alone, so that
 * a tablet moved to another truck never sends the old truck's points as its own.
 */
class Cab(
    paired: PairedTablet,
    private val directory: File,
    http: OkHttpClient,
    private val now: () -> Instant = Instant::now,
    auth: TokenProvider = DeviceCredential(paired.server, paired.deviceId, paired.secret, http),
) {
    private val client = OllieClient(paired.server, auth, http)
    // A page that stalls is given up soon: until then, a tablet moved to another truck could not start there.
    private val scans = OllieClient(paired.server, auth, http, timeoutMillis = 15_000)
    private val saved = File(directory, "last.json")
    private val syncing = Mutex()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    // As the server last gave it; `state` has the waiting actions on top.
    @Volatile private var known = Known()
    private val showing = Mutex()
    @Volatile private var syncedAt: Instant? = null
    // Syncs in a row that something stopped.
    private var failures = 0
    // Syncs the server answered.
    private val turns = MutableStateFlow(0)
    // The trip and places the tips were last read for, and when.
    private var tipsOf: Pair<String, List<Pair<String, String>>>? = null
    private var tipsAt = Instant.EPOCH
    // The version the trip changes were last read at, and when.
    private var newsOf: String? = null
    private var newsAt = Instant.EPOCH
    // What the permit book was last read for, and when.
    private var bookOf: List<Any?>? = null
    private var bookAt = Instant.EPOCH
    private val papers = Kept(File(directory, "papers"), now)
    private val logos = Kept(File(directory, "logo"), now)
    // The versions of what is in `known`: what still has the same need not be read again.
    @Volatile private var seen = NOTHING
    @Volatile private var health: TabletHealth? = null
    private var healthSent: Pair<Opt<Boolean?>, Instant>? = null
    private val fetching = Mutex()
    private val fetch = Channel<Unit>(Channel.CONFLATED)
    private val mutable = MutableStateFlow(CabState())
    val state: StateFlow<CabState> = mutable.asStateFlow()

    private val points = FilePositionQueue(File(directory, "positions"))
    val reporter = PositionReporter(client, points)

    private val outbox = Outbox(
        File(directory, "actions"),
        client,
        now,
        // Into what is saved too: with no answer to the reading that follows,
        // the screen must not ask for the same thing again.
        onSent = { sent ->
            save(known.with(sent.action))
            // The server may have made something else of it.
            seen = NOTHING
        },
    )

    @Serializable
    private data class Known(
        val self: TabletSelf = TabletSelf(),
        val trips: List<Trip> = emptyList(),
        val trailers: List<Trailer> = emptyList(),
        val hours: List<HoursLeft> = emptyList(),
        val tips: List<TripTipsItemsItem> = emptyList(),
        val book: PermitBook? = null,
        val unconfirmed: List<TripToConfirm> = emptyList(),
    )

    private fun Known.with(action: Action): Known = when (action) {
        is Action.Hook, is Action.Drop -> copy(trailers = trailers.with(action))
        is Action.Hours -> copy(hours = hours.filter { it.driverId != action.hours.driverId } +
            (hours.firstOrNull { it.driverId == action.hours.driverId } ?: HoursLeft(action.hours.driverId.orEmpty(), "")).with(action))
        is Action.Confirm -> copy(unconfirmed = unconfirmed.without(action))
        else -> copy(trips = trips.with(action))
    }

    // A trip saved by an older version of the app may lack what this one needs. The truck, crew and choices still stand.
    private fun read(saved: JsonObject): Known = try {
        OllieJson.decodeFromJsonElement(Known.serializer(), saved)
    } catch (_: SerializationException) {
        Known(self = OllieJson.decodeFromJsonElement(TabletSelf.serializer(), saved.getValue("self")))
    }

    /** Shows what was known before the app started. Call once, first. */
    suspend fun load() {
        known = withContext(Dispatchers.IO) {
            runCatching { read(OllieJson.parseToJsonElement(saved.readText()).jsonObject) }.getOrDefault(Known())
        }
        show()
    }

    /** Keeps what the driver did and shows it at once. Returns its key, for [undo]. */
    suspend fun act(action: Action): String {
        val key = outbox.add(action).single().key
        show()
        wake.trySend(Unit)
        return key
    }

    /** False when it has already gone. */
    suspend fun undo(key: String): Boolean = outbox.undo(key).also { show() }

    suspend fun dismiss(refused: Refused) {
        outbox.dismiss(refused.queued.key)
        show()
    }

    /** Syncs now rather than at the next turn: the app came on screen, or the network came back. */
    fun hurry() {
        wake.trySend(Unit)
    }

    /**
     * Syncs now if the last time is [after] or longer ago: on battery the tablet sleeps through its turns, until a
     * fix wakes it. True when it does, for the caller to keep the tablet awake meanwhile.
     */
    fun catchUp(after: Duration): Boolean {
        val due = syncedAt?.let { Duration.between(it, now()).abs() >= after } == true
        if (due) hurry()
        return due
    }

    /** Says how the tablet is doing. The office hears of it every 5 minutes, and at once when power comes or goes. */
    fun report(health: TabletHealth) {
        val before = this.health
        this.health = health
        if (before?.onPower != health.onPower) hurry()
    }

    /** Holds a line open to the server, until cancelled, so that what the office changes is read within seconds. */
    suspend fun listen() {
        while (true) {
            try {
                client.me.changesStream().collect { if (it != seen) hurry() }
            } catch (_: OllieException) {
                // Taken off its truck, or a server that has no such line: the usual turns still ask.
            }
            // Not before the server answers again.
            val turn = turns.value
            delay(30_000)
            turns.first { it != turn }
        }
    }

    /** Sends and reads, until cancelled. [onScreen] says whether anybody can see the app. */
    suspend fun run(onScreen: () -> Boolean): Unit = coroutineScope {
        // Beside the rest: a scanned page over a weak signal must not hold up an arrival.
        launch {
            for (x in fetch) {
                fetchLogo()
                fetchPapers()
            }
        }
        while (true) {
            sync(onScreen())
            val state = mutable.value
            val usual = if (onScreen() || state.waiting > 0) 60_000L else 300_000L
            val next = outbox.nextIn()
            val wait = when {
                state.removed || state.shut != null -> 300_000L
                next == null || !state.online -> usual
                // Just past the time left for Undo, or what the server asked for; longer each time something stops it.
                else -> maxOf(next + 500, if (failures > 0) 9_000L shl failures.coerceAtMost(5) else 0).coerceAtMost(usual)
            }
            withTimeoutOrNull(wait) { wake.receive() }
        }
    }

    /** Sends what is due, then reads this tablet and its trips, and with [miles] how far the next stop is and when the truck should be there. */
    suspend fun sync(miles: Boolean = false) {
        syncing.withLock {
            syncedAt = now()
            read()
            if (mutable.value.answered) sendHealth()
        }
        // Last, with the screen up to date: the routing service can be slow.
        if (miles && mutable.value.answered) readWay(known.trips)
    }

    private suspend fun read() {
        try {
            var stopped: OllieException? = null
            try {
                outbox.flush()
            } catch (e: OllieException) {
                if (e.shut() != null) throw e
                stopped = e
            }
            // Even when sending stopped: one action in trouble must not leave the trip out of date.
            // Asked before the rest: what changes in between is read again next time, not missed.
            val versions = part(null) { client.me.changes() } ?: NOTHING
            // Other choices let it see other things.
            if (!same(versions) { it.choices }) seen = NOTHING
            val self = if (same(versions) { it.crew } && same(versions) { it.brand }) known.self else client.tabletSelf()
            // Kept before it counts as seen: what follows can fail.
            if (self != known.self) save(known.copy(self = self))
            seen = seen.copy(choices = versions.choices, crew = versions.crew, brand = versions.brand)
            val choices = self.tablet
            val trips = when {
                !choices.run { trip || checkCalls || hours || trailers } -> emptyList()
                same(versions) { it.trip } -> known.trips
                choices.run { trip || checkCalls || hours } -> ownTrips().also { seen = seen.copy(trip = versions.trip) }
                // Only to know where a trailer is dropped, and not every server lets a tablet ask for that alone.
                else -> part(null) { ownTrips() }?.also { seen = seen.copy(trip = versions.trip) }.orEmpty()
            }
            save(
                Known(
                    self, trips,
                    known.trailers.takeIf { choices.trailers }.orEmpty(),
                    known.hours.takeIf { choices.hours }.orEmpty(),
                    known.tips.takeIf { choices.trip }.orEmpty(),
                    known.book.takeIf { choices.permitBook },
                    known.unconfirmed.takeIf { choices.trip }.orEmpty(),
                ),
            )
            // Refused because the server's own geofence had it already: nothing for the driver to do.
            outbox.refused().filter { trips.have(it.queued.action) || it.code == "trip-state" && trips.over(it.queued.action) }.forEach { outbox.dismiss(it.queued.key) }
            show()
            // Each shown as it comes, and asked once: one that is slow or lost holds up nothing already read.
            if (choices.trip) readNews(versions.trip) else newsOf = null
            if (!choices.trailers) seen = seen.copy(equipment = versions.equipment)
            else if (!same(versions) { it.equipment }) part(null) { client.me.equipment(ONCE).trailers.map(Trailer::of) }?.let {
                save(known.copy(trailers = it))
                seen = seen.copy(equipment = versions.equipment)
            }
            if (choices.hours) save(known.copy(hours = part(known.hours) { client.hos.available(options = ONCE).items.map { it.left(now(), behind()) } }))
            if (versions.tips != null && !same(versions) { it.tips }) tipsOf = null
            seen = seen.copy(tips = versions.tips)
            if (choices.trip) readTips(TripNow.of(trips), versions.tips != null) else tipsOf = null
            readBook(choices.permitBook, trips)
            // One unlisted is the last logo, or none: the new one is shown when it is here.
            self.brand?.logo?.let { if (logos.wants(it)) fetch.trySend(Unit) } ?: logos.only(emptySet())
            failures = if (stopped == null) 0 else failures + 1
            turns.value++
            mutable.update { it.copy(online = stopped == null || stopped is OllieApiException, removed = false, shut = null) }
        } catch (e: OllieAuthException) {
            val removed = e.status == 401
            val shut = e.shut()
            mutable.update { it.copy(online = removed || shut != null, removed = removed, shut = shut ?: it.shut.takeUnless { removed }) }
        } catch (e: OllieException) {
            failures++
            // Without an answer of the server's own, or with a fault, a closed company is as closed as it was.
            val said = e is OllieApiException && e.type != null && e.status < 500
            mutable.update { it.copy(online = e is OllieApiException, shut = e.shut() ?: it.shut.takeUnless { said }) }
        } catch (e: IOException) {
            // The disk: what is shown stays, and a later turn tries again.
            failures++
        }
        if (mutable.value.shut != null) outbox.forgive()
        show()
    }

    // Nothing is the same for a server that has no versions.
    private inline fun same(versions: TabletVersions, part: (TabletVersions) -> String?): Boolean = part(versions).let { it != null && it == part(seen) }

    private suspend fun ownTrips() = client.trips.list(status = listOf("dispatched", "in_transit")).items

    // Now and then with nothing new too: a trip that ended has no version, and may be confirmed elsewhere.
    private suspend fun readNews(version: String?) {
        if (version != null && version == newsOf && Duration.between(newsAt, now()).abs() < if (known.unconfirmed.any { it.what in ENDS }) ENDS_LAST else NEWS_LAST) return
        val read = part(null) { client.me.tripChanges(ONCE).items } ?: return
        save(known.copy(unconfirmed = read))
        newsOf = version
        newsAt = now()
        show()
    }

    // They change seldom: read again for another trip or other stops, and now and then when the server does not say of a new hazard.
    private suspend fun readTips(trip: TripNow?, told: Boolean) {
        val asked = trip?.trip?.let { t -> t.id to t.stops.orEmpty().map { it.id to it.facility.id } }
        if (asked == tipsOf && (told || Duration.between(tipsAt, now()).abs() < TIPS_LAST)) return
        val read = if (trip == null) emptyList() else part(null) { client.trips.tips(trip.trip.id, ONCE).items } ?: return
        save(known.copy(tips = read))
        tipsOf = asked
        tipsAt = now()
    }

    // Read again for another trip, trailer or driver, and now and then for a paper the office added.
    private suspend fun readBook(on: Boolean, trips: List<Trip>) {
        if (!on) {
            // Each time: the app may have stopped between forgetting the book and its pages.
            papers.only(emptySet())
            bookOf = null
            return
        }
        val asked = listOf(trips.map { it.id }, known.trailers.map { it.ref }, known.self.roster.map { it.driverProfileId })
        if (asked != bookOf || Duration.between(bookAt, now()).abs() >= BOOK_LAST) {
            part(null) { client.me.permitBook(ONCE) }?.let {
                papers.only(it.pages().map { page -> page.name }.toSet())
                save(known.copy(book = it))
                bookOf = asked
                bookAt = now()
            }
        }
        if (missing().isNotEmpty()) fetch.trySend(Unit)
    }

    private fun missing(): List<PaperPage> = known.book?.pages().orEmpty().filter { papers.wants(it.name) }

    // Whether positions wait that should have gone by now, as after a stretch without signal.
    private suspend fun behind(): Boolean = try {
        points.peek(1).firstOrNull()?.recordedAt?.instant()?.let { Duration.between(it, now()) > BEHIND } == true
    } catch (_: IOException) {
        true
    }

    // Never stops the rest: the next turn is a minute or five away.
    private suspend fun sendHealth() {
        val health = health ?: return
        val last = healthSent
        if (last != null && last.first == health.onPower && Duration.between(last.second, now()).abs() < HEALTH_LAST) return
        val unsent = mutable.value.waiting + try { points.size() } catch (_: IOException) { 0 }
        try {
            client.me.reportHealth(health.copy(unsent = unsent.toLong()), ONCE)
        } catch (_: OllieApiException) {
            // Such as a server without it: no use asking again at once.
        } catch (_: OllieException) {
            return
        }
        healthSent = health.onPower to now()
    }

    /** Keeps the company's logo, if this tablet does not have it yet. */
    suspend fun fetchLogo(): Unit = fetching.withLock {
        val brand = known.self.brand ?: return
        val name = brand.logo?.takeIf(logos::wants) ?: return
        logos.fetch(name) { scans.logo(brand.logoUrl.orEmpty()) }
        if (logos.file(name) != null) logos.only(setOf(name))
        show()
    }

    /** Keeps the pages of the permit book that this tablet does not have yet. */
    suspend fun fetchPapers(): Unit = fetching.withLock {
        for (page in missing()) {
            if (!papers.fetch(page.name) { scans.me.permitBookPage(page.documentId, page.page, RequestOptions(retry = RetryPolicy.NONE)) }) return
            show()
        }
    }

    /** A kept page of the permit book; null when it is not on the tablet. */
    fun paper(page: PaperPage): File? = papers.file(page.name)

    // One the server cannot give leaves the rest as good as they are.
    private suspend fun <T> part(old: T, read: suspend () -> T): T = try {
        read()
    } catch (e: OllieApiException) {
        if (e.shut() != null) throw e
        old
    } catch (_: OllieResponseException) {
        old
    } catch (_: OllieTimeoutException) {
        old
    }

    /** Trailers standing free whose number starts with [unit]; null when the server cannot be asked. */
    suspend fun findTrailers(unit: String): List<AvailableTrailer>? = try {
        client.me.availableTrailers(unit.ifBlank { null }, 20, RequestOptions(retry = RetryPolicy.NONE)).items
    } catch (_: OllieException) {
        null
    }

    // Only worth showing: a server without a routing service, or one that is slow, changes nothing else.
    private suspend fun readWay(trips: List<Trip>) {
        val trip = TripNow.of(trips) ?: return
        val route = asked { client.trips.route(trip.trip.id, NO_RETRY) } ?: return
        val truck = route.truck
        val at = truck?.recordedAt?.instant()
        val stopId = route.legs.firstOrNull { it.progress == "current" }?.stopId
        if (at == null || stopId == null) return mutable.update { it.copy(miles = null, estimate = null) }
        val plan = if (known.self.tablet.hours) asked { client.trips.hoursPlan(trip.trip.id, options = NO_RETRY) } else null
        val byRoad = truck.milesToNextStop
        // Too far off the route for its miles, the plan still has some, from the same place.
        val miles = byRoad ?: plan?.takeIf { p -> p.warnings.none { it.code == HosPlanWarningsItemCodeValues.PROGRESS_ESTIMATED } }
            ?.stops?.firstOrNull()?.takeIf { it.tripStopId == stopId }?.miles
        mutable.update {
            it.copy(miles = byRoad?.let { left -> Miles(stopId, left, at) }, estimate = miles?.let { left -> estimate(stopId, left, truck.minutesToNextStop.takeIf { byRoad != null }, at, plan) })
        }
    }

    private suspend fun <T : Any> asked(read: suspend () -> T): T? = try {
        withTimeoutOrNull(10_000) { read() }
    } catch (_: OllieException) {
        null
    }

    // One at a time, or a slower one could put back what a later one took away.
    private suspend fun show() = showing.withLock {
        val waiting = outbox.waiting()
        val refused = outbox.refused().firstOrNull()
        mutable.update { s ->
            s.copy(
                self = known.self,
                trips = waiting.fold(known.trips) { trips, queued -> trips.with(queued.action) },
                waiting = waiting.size,
                refused = refused,
                trailers = waiting.fold(known.trailers) { on, queued -> on.with(queued.action) },
                hours = known.hours.crew(known.self, waiting),
                tips = known.tips,
                unconfirmed = waiting.fold(known.unconfirmed) { news, queued -> news.without(queued.action) },
                book = known.book,
                papersMissing = missing().size,
                logo = known.self.brand?.logo?.let(logos::file),
            )
        }
    }

    private suspend fun save(next: Known) {
        known = next
        withContext(Dispatchers.IO) {
            try {
                directory.mkdirs()
                val temp = File(directory, "last.json.tmp")
                temp.writeText(OllieJson.encodeToString(Known.serializer(), next))
                Files.move(temp.toPath(), saved.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: IOException) {
                // A full disk costs only what shows after a restart without signal.
            }
        }
    }
}

private val NO_RETRY = RequestOptions(retry = RetryPolicy.NONE)
private val TIPS_LAST: Duration = Duration.ofMinutes(5)
private val NEWS_LAST: Duration = Duration.ofHours(1)
private val ENDS_LAST: Duration = Duration.ofMinutes(5)
// Less than the usual turn, so that one a little early does not put it off for another.
private val HEALTH_LAST: Duration = Duration.ofMinutes(4)
private val BEHIND: Duration = Duration.ofMinutes(2)
private val BOOK_LAST: Duration = Duration.ofMinutes(15)

private val NOTHING = TabletVersions(null, null, null, null, null, null)
private val ONCE = RequestOptions(retry = RetryPolicy.NONE, timeoutMillis = 10_000)

// The trips as they will be once the server has the action.
private fun List<Trip>.with(action: Action): List<Trip> = when (action) {
    is Action.Arrive -> stop(action.tripId, action.stopId) { it.copy(actualArrival = action.at) }
    is Action.Depart -> stop(action.tripId, action.stopId) { it.copy(actualArrival = it.actualArrival ?: action.at, actualDeparture = action.at) }
    is Action.CheckCall -> action.call.eta.orNull()?.let { eta -> stop(action.tripId, action.call.tripStopId.orNull()) { it.copy(eta = eta) } } ?: this
    is Action.Hook, is Action.Drop, is Action.Hours, is Action.Confirm -> this
}

private fun List<Trip>.have(action: Action): Boolean {
    fun find(tripId: String, stopId: String) = firstOrNull { it.id == tripId }?.stops?.firstOrNull { it.id == stopId }
    return when (action) {
        is Action.Arrive -> find(action.tripId, action.stopId)?.actualArrival != null
        is Action.Depart -> find(action.tripId, action.stopId)?.actualDeparture != null
        is Action.CheckCall, is Action.Hook, is Action.Drop, is Action.Hours -> false
        // What still waits is asked again by itself, and the driver can do nothing about the rest.
        is Action.Confirm -> true
    }
}

// Its trip is done or cancelled: when the truck was where no longer matters to the driver.
private fun List<Trip>.over(action: Action): Boolean = when (action) {
    is Action.Arrive -> none { it.id == action.tripId }
    is Action.Depart -> none { it.id == action.tripId }
    is Action.CheckCall, is Action.Hook, is Action.Drop, is Action.Hours, is Action.Confirm -> false
}

private fun List<TripToConfirm>.without(action: Action): List<TripToConfirm> =
    if (action !is Action.Confirm) this
    else filterNot { it.tripId == action.tripId && it.driver.id == action.driverId && it.version <= action.version }

private fun List<Trip>.stop(tripId: String, stopId: String?, change: (TripStop) -> TripStop): List<Trip> = map { trip ->
    if (trip.id != tripId) trip else trip.copy(stops = trip.stops?.map { if (it.id == stopId) change(it) else it })
}
