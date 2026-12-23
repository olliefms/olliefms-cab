package org.olliefms.cab.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer
import okhttp3.OkHttpClient
import org.olliefms.sdk.Decode
import org.olliefms.sdk.OllieClient
import org.olliefms.sdk.Operations
import org.olliefms.sdk.models.DevicesPairRequest

/** What the company lets this truck's tablet do. The defaults stand in for a server that does not say. */
@Serializable
data class TabletChoices(
    val trip: Boolean = true,
    val checkCalls: Boolean = true,
    val trailers: Boolean = true,
    val hours: Boolean = true,
    val permitBook: Boolean = true,
    val defects: Boolean = false,
    val scaleTickets: Boolean = false,
    val photos: Boolean = false,
    val locationOffCharger: String = LESS,
    /** Between points while moving. */
    val locationSeconds: Int = 15,
    /** The same off the charger, with [LESS]. */
    val locationOffChargerSeconds: Int = 300,
) {
    companion object {
        const val NORMAL = "normal"
        const val LESS = "less"
        const val PAUSED = "paused"
    }
}

/** The tablet as the server knows it (`GET /v1/me`). */
@Serializable
data class TabletSelf(
    val truck: Truck? = null,
    val roster: List<Seated> = emptyList(),
    val tablet: TabletChoices = TabletChoices(),
) {
    @Serializable
    data class Truck(val id: String, val unitNumber: String? = null)

    @Serializable
    data class Seated(val driverProfileId: String, val name: String? = null)
}

/** What pairing gives, once: the tablet's own sign-in. */
@Serializable
data class PairedTablet(val server: String, val deviceId: String, val name: String, val secret: String) {
    // The secret stays out of logs.
    override fun toString() = "PairedTablet($server, $deviceId, $name)"
}

/** Trades the office's one-time code for this tablet's own sign-in. A wrong, used or expired code is a 401. */
suspend fun pair(link: PairingLink, http: OkHttpClient): PairedTablet {
    // The secret must not follow a redirect to another address.
    val answer = OllieClient(link.server, http = http.newBuilder().followRedirects(false).build()).devices.pair(DevicesPairRequest(link.code))
    return PairedTablet(link.server, answer.device.id, answer.device.name, answer.secret)
}

// The SDK has no names for the seated drivers yet, though the server sends them. Once it does, use its me.get().
internal suspend fun OllieClient.tabletSelf(): TabletSelf =
    transport.call(Operations.meGet, mapOf(), listOf(), null, Decode.Json(serializer<TabletSelf>()))
