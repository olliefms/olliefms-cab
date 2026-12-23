package org.olliefms.cab.core

import java.time.Instant
import org.olliefms.sdk.models.CheckCallCreate

/** The three choices on the check call screen. */
enum class CallStatus { ON_SCHEDULE, DELAYED, PROBLEM }

/**
 * What to send for a check call. The call is about the current stop. A new ETA is
 * for the stop ahead: once the truck has arrived that is another stop, so the
 * ETA goes to it by itself, first, for the office to have it when the call comes in.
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
): List<Action> {
    val same = now.ahead?.id == now.current?.id
    val call = CheckCallCreate(
        status = when (status) {
            CallStatus.ON_SCHEDULE -> if (now.arrived) "at_stop" else "en_route"
            CallStatus.DELAYED -> "delayed"
            CallStatus.PROBLEM -> "issue"
        },
        delayReason = delayReason.takeIf { status == CallStatus.DELAYED },
        recordedAt = at.toString(),
        tripStopId = now.current?.id,
        lat = lat,
        lng = lng,
        eta = eta?.takeIf { same }?.toString(),
    )
    val ahead = now.ahead
    return listOfNotNull(
        if (eta != null && ahead != null && !same) Action.Eta(now.trip.id, ahead.id, eta.toString()) else null,
        Action.CheckCall(now.trip.id, call),
    )
}
