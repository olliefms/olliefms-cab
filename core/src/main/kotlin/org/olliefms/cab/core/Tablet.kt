package org.olliefms.cab.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.serializer
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import org.olliefms.sdk.Decode
import org.olliefms.sdk.OllieClient
import org.olliefms.sdk.OperationMeta
import org.olliefms.sdk.Operations
import org.olliefms.sdk.RequestOptions
import org.olliefms.sdk.RetryPolicy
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
    val brand: Brand? = null,
) {
    @Serializable
    data class Truck(val id: String, val unitNumber: String? = null)

    @Serializable
    data class Seated(val driverProfileId: String, val name: String? = null)

    /** The company. Its logo is a path on the server, another one when the logo changes. */
    @Serializable
    data class Brand(val name: String, val mainColor: String? = null, val logoUrl: String? = null, @Serializable(AnyPalette::class) val palette: Palette? = null) {
        internal val logo: String? get() = logoUrl?.takeIf { it.startsWith("/") }?.substringAfterLast('/')
    }

    /** The company's colours, by the server's names for them: a set of its own for these screens. See [companyColors]. */
    @Serializable
    data class Palette(val tablet: Shades? = null)

    @Serializable
    data class Shades(val light: Map<String, String> = emptyMap(), val dark: Map<String, String> = emptyMap())
}

// Colours in a shape not known here must not cost the tablet the rest of the answer: what is no colour is left out.
internal object AnyPalette : JsonTransformingSerializer<TabletSelf.Palette>(TabletSelf.Palette.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        val tablet = (element as? JsonObject)?.get("tablet") as? JsonObject ?: return JsonObject(emptyMap())
        val modes = listOf("light", "dark").associateWith { mode ->
            JsonObject((tablet[mode] as? JsonObject).orEmpty().filterValues { it is JsonPrimitive && it.isString })
        }
        return JsonObject(mapOf("tablet" to JsonObject(modes)))
    }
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

// Not the SDK's me.get(), which needs every field: a server a version behind must not leave the tablet with nothing.
internal suspend fun OllieClient.tabletSelf(): TabletSelf =
    transport.call(Operations.meGet, mapOf(), listOf(), null, Decode.Json(serializer<TabletSelf>()))

// Public, and at an address of its own for each logo, so not one of the SDK's operations.
internal suspend fun OllieClient.logo(path: String): ResponseBody =
    transport.call(OperationMeta("brand.logo", "GET", path, idempotent = false, retrySafe = true, public = true, scopes = null), mapOf(), listOf(), null, Decode.Binary, RequestOptions(retry = RetryPolicy.NONE))
