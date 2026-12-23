package org.olliefms.cab.core

import java.time.Duration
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
    /** When the rest under way began, if it was before [asOf]. */
    val restingSince: String? = null,
    /** When they were as given here: the server works out what is left each time it is asked. */
    val readAt: String? = null,
) {
    /** Whether the figures still hold. Without signal they stop counting down. */
    fun fresh(now: Instant): Boolean =
        drive != null && readAt?.instant()?.let { Duration.between(it, now).abs() < LASTS } == true

    companion object {
        const val DRIVE = 660L
        const val SHIFT = 840L
        const val CYCLE = 4_200L
        val LASTS: Duration = Duration.ofMinutes(15)
    }
}

internal fun HosAvailable.left(at: Instant) = HoursLeft(
    driver.id, driver.name, now?.driveMinutes, now?.windowMinutes, now?.cycleMinutes,
    entered?.status, entered?.asOf, entered?.restingSince, at.stamp(),
)

/** The driver's hours as they are [at] this moment. */
fun HoursLeft.enter(status: String, drive: Long, shift: Long, cycle: Long, at: Instant): Action.Hours = Action.Hours(
    HosHoursCreate(
        driverId = driverId, asOf = at.stamp(), status = status, driveMinutes = drive, windowMinutes = shift, cycleMinutes = cycle,
        restingSince = (restingSince ?: asOf)?.takeIf { stillResting(status, drive, shift, cycle) },
    ),
)

// A rest only gives time back: with less left than before, the driver has worked since. From off duty to the
// sleeper is a new one, since the server takes all of a sleeper rest to be in the berth.
private fun HoursLeft.stillResting(status: String, drive: Long, shift: Long, cycle: Long): Boolean =
    (this.status == "off_duty" && status == "off_duty" || this.status == "sleeper" && status in setOf("off_duty", "sleeper")) &&
        this.drive != null && drive >= this.drive && this.shift != null && shift >= this.shift && this.cycle != null && cycle >= this.cycle

/** Minutes left moved by a button, to a multiple of five, within what the rule allows. */
fun moveMinutes(from: Long, by: Long, most: Long): Long = ((from + by) / 5 * 5).coerceIn(0, most)

/** The seated drivers, with the hours the server has or this tablet is still to send. */
internal fun List<HoursLeft>.crew(self: TabletSelf, waiting: List<Queued>): List<HoursLeft> = self.roster.map { seated ->
    val read = firstOrNull { it.driverId == seated.driverProfileId } ?: HoursLeft(seated.driverProfileId, seated.name.orEmpty())
    waiting.map { it.action }.filterIsInstance<Action.Hours>().lastOrNull { it.hours.driverId == read.driverId }?.let { read.with(it) } ?: read
}

internal fun HoursLeft.with(entered: Action.Hours): HoursLeft = entered.hours.let {
    copy(
        drive = it.driveMinutes, shift = it.windowMinutes, cycle = it.cycleMinutes, status = it.status,
        asOf = it.asOf, restingSince = it.restingSince, readAt = it.asOf,
    )
}
