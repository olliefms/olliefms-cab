package org.olliefms.cab.core

import java.time.Instant
import org.olliefms.sdk.models.CheckCallCreate
import org.olliefms.sdk.orAbsent

/** The three choices on the check call screen. */
enum class CallStatus { ON_SCHEDULE, DELAYED, PROBLEM }

/**
 * What to send for a check call. It is about the current stop, unless it gives
 * a new ETA after the truck has arrived: that is for the stop ahead, and the
 * server writes an ETA to the stop the call is about.
 *
 * @param delayReason the server's word, with [CallStatus.DELAYED] only
 * @param eta null when the driver left it as it was
 */
fun checkCall(
    now: TripNow,
    status: CallStatus,
    delayReason: String?,
    eta: Instant?,
    at: Instant,
    lat: Double? = null,
    lng: Double? = null,
): Action.CheckCall {
    val about = if (eta != null) now.ahead else now.current
    return Action.CheckCall(
        now.trip.id,
        CheckCallCreate(
            status = when (status) {
                CallStatus.ON_SCHEDULE -> if (now.arrived && about == now.current) "at_stop" else "en_route"
                CallStatus.DELAYED -> "delayed"
                CallStatus.PROBLEM -> "issue"
            },
            delayReason = delayReason.takeIf { status == CallStatus.DELAYED }.orAbsent(),
            recordedAt = at.stamp(),
            tripStopId = about?.id.orAbsent(),
            lat = lat.orAbsent(),
            lng = lng.orAbsent(),
            eta = eta?.takeIf { about != null }?.stamp().orAbsent(),
        ),
    )
}
