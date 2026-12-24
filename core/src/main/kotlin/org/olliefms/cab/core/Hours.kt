package org.olliefms.cab.core

import java.time.Duration
import java.time.Instant
import kotlinx.serialization.Serializable
import org.olliefms.sdk.models.HosAvailable
import org.olliefms.sdk.models.HosHoursCreate
import org.olliefms.sdk.orAbsent
import org.olliefms.sdk.orNull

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
    /** Carried on since they were entered by what the truck was seen to do. Null when saved by a version that did not know. */
    val estimated: Boolean? = null,
    /** A long time parked was taken for a rest, which only the driver can say. */
    val restGuessed: Boolean = false,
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

/** [behind]: the server has yet to hear where the truck was lately. */
internal fun HosAvailable.left(at: Instant, behind: Boolean): HoursLeft {
    // Once the driver has worked since the entry, or may have, its duty status and rest are over. Saved again, they
    // would hide that work. A rest never takes driving time or cycle, so where those went down it ended.
    val stands = estimate == null && !(
        entered?.status in RESTS &&
            (behind || now != null && entered != null && (now!!.driveMinutes < entered!!.driveMinutes || now!!.cycleMinutes < entered!!.cycleMinutes))
        )
    return HoursLeft(
        driver.id, driver.name, now?.driveMinutes, now?.windowMinutes, now?.cycleMinutes,
        entered?.status.takeIf { stands }, entered?.asOf, entered?.restingSince.takeIf { stands }, at.stamp(),
        estimate != null, estimate?.rests?.isNotEmpty() == true,
    )
}

private val RESTS = setOf("off_duty", "sleeper")

/** The driver's hours as they are [at] this moment. */
fun HoursLeft.enter(status: String, drive: Long, shift: Long, cycle: Long, at: Instant): Action.Hours {
    val since = (restingSince ?: asOf)?.takeIf { stillResting(status, drive, shift, cycle, at) }?.instant()
    return Action.Hours(
        HosHoursCreate(
            driverId = driverId, asOf = at.stamp(), status = status, driveMinutes = drive, windowMinutes = shift, cycleMinutes = cycle,
            // The office's clock may be ahead of this one.
            restingSince = since?.let { minOf(it, at).stamp() }.orAbsent(),
        ),
    )
}

// Whether the rest the server knows of goes on. Too short a rest makes a plan late; one that hides work makes it
// unlawful, so any doubt starts a new one. At rest the shift still runs down, but driving time and the cycle don't.
// From off duty to the sleeper is a new one, since the server takes all of a sleeper rest to be in the berth.
private fun HoursLeft.stillResting(status: String, drive: Long, shift: Long, cycle: Long, at: Instant): Boolean {
    if (!(this.status == "off_duty" && status == "off_duty" || this.status == "sleeper" && status in RESTS)) return false
    if (estimated == null) return false
    val read = readAt?.instant() ?: return false
    if (this.drive == null || this.shift == null || this.cycle == null) return false
    if (shift < this.shift - Duration.between(read, at).toMinutes() - ROUNDING) return false
    // Not read lately, time given back may come from another rest, with work before it.
    return if (fresh(at)) drive >= this.drive - ROUNDING && cycle >= this.cycle - ROUNDING
    else drive == this.drive && cycle == this.cycle && shift <= this.shift
}

private const val ROUNDING = 5L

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
        asOf = it.asOf, restingSince = it.restingSince.orNull(), readAt = it.asOf, estimated = false, restGuessed = false,
    )
}
