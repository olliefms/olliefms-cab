package org.olliefms.cab.core

import java.time.Instant
import kotlinx.serialization.Serializable
import org.olliefms.sdk.models.HosAvailable
import org.olliefms.sdk.models.HosHoursCreate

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

        fun of(h: HosAvailable) = HoursLeft(
            h.driver.id, h.driver.name, h.now?.driveMinutes, h.now?.windowMinutes, h.now?.cycleMinutes, h.entered.status, h.entered.asOf,
        )
    }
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
