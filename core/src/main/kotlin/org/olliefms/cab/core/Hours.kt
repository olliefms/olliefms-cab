package org.olliefms.cab.core

import java.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import org.olliefms.sdk.Decode
import org.olliefms.sdk.OllieClient
import org.olliefms.sdk.Operations
import org.olliefms.sdk.Page
import org.olliefms.sdk.models.HosAvailableDriver
import org.olliefms.sdk.models.HosHoursCreate
import org.olliefms.sdk.models.HosHoursLeft

/** What a driver has left, for planning only: never a log or a record of duty status. Minutes; null when not known. */
@Serializable
data class HoursLeft(
    val driverId: String,
    val name: String,
    val drive: Long? = null,
    val shift: Long? = null,
    val cycle: Long? = null,
    val status: String? = null,
    /** When they were entered. */
    val asOf: String? = null,
) {
    companion object {
        const val DRIVE = 660L
        const val SHIFT = 840L
        const val CYCLE = 4_200L

    }
}

// The SDK's own model has `entered` never null, but it is until somebody enters hours, and then nothing decodes.
@Serializable
private data class Available(val driver: HosAvailableDriver, val entered: Entered?, val now: HosHoursLeft?) {
    @Serializable
    data class Entered(val status: String, val asOf: String)
}

internal suspend fun OllieClient.hoursLeft(): List<HoursLeft> =
    transport.call(Operations.hosAvailable, mapOf(), listOf(), null, Decode.Json(serializer<Page<Available>>())).items.map {
        HoursLeft(it.driver.id, it.driver.name, it.now?.driveMinutes, it.now?.windowMinutes, it.now?.cycleMinutes, it.entered?.status, it.entered?.asOf)
    }

fun enterHours(driverId: String, status: String, drive: Long, shift: Long, cycle: Long, at: Instant): Action.Hours =
    Action.Hours(HosHoursCreate(driverId = driverId, asOf = at.stamp(), status = status, driveMinutes = drive, windowMinutes = shift, cycleMinutes = cycle))

/** Minutes left moved by a button, to a multiple of five, within what the rule allows. */
fun moveMinutes(from: Long, by: Long, most: Long): Long = ((from + by) / 5 * 5).coerceIn(0, most)

/** The seated drivers, with the hours the server has or this tablet is still to send. */
internal fun List<HoursLeft>.crew(self: TabletSelf, waiting: List<Queued>): List<HoursLeft> = self.roster.map { seated ->
    val read = firstOrNull { it.driverId == seated.driverProfileId } ?: HoursLeft(seated.driverProfileId, seated.name.orEmpty())
    waiting.map { it.action }.filterIsInstance<Action.Hours>().lastOrNull { it.hours.driverId == read.driverId }?.let { read.with(it) } ?: read
}

internal fun HoursLeft.with(entered: Action.Hours): HoursLeft = entered.hours.let {
    copy(drive = it.driveMinutes, shift = it.windowMinutes, cycle = it.cycleMinutes, status = it.status, asOf = it.asOf)
}
