package org.olliefms.cab.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.olliefms.sdk.models.AvailableTrailer
import org.olliefms.sdk.models.EquipmentTrailer
import org.olliefms.sdk.models.HookTrailers

/** A trailer on the truck, or one to hook: how the server is told which, and how the driver knows it. */
@Serializable
data class Trailer(val ref: JsonObject, val unit: String, val type: String? = null) {
    companion object {
        /** The most the server takes behind one truck. */
        const val MOST = 3

        fun of(t: EquipmentTrailer) = Trailer(known(t.id), t.unitNumber, t.type)

        fun of(t: AvailableTrailer) = Trailer(known(t.id), t.unitNumber, t.type)

        /** One by its number alone: the server finds it when it is recorded once. */
        fun numbered(unit: String) = Trailer(buildJsonObject { put("unitNumber", unit) }, unit)

        /** One nobody has recorded, for the office to check. [ownership] is carrier, customer or other. */
        fun new(unit: String, owner: String, ownership: String, type: String) = Trailer(
            buildJsonObject {
                put("unitNumber", unit)
                put("ownerName", owner)
                put("ownership", ownership)
                put("type", type)
            },
            unit, type,
        )

        private fun known(id: String) = buildJsonObject { put("trailerId", id) }
    }
}

/** The server is told every trailer on the truck after the change. */
private fun change(after: List<Trailer>, droppedAt: String? = null) =
    Action.Trailers(HookTrailers(after.map { it.ref }, droppedAt), after)

fun hook(on: List<Trailer>, trailer: Trailer): Action.Trailers = change(on + trailer)

/** Leaves [trailer] at the stop the truck is at, or at no place known when it is between stops. */
fun drop(on: List<Trailer>, trailer: Trailer, now: TripNow?): Action.Trailers =
    change(on - trailer, now?.takeIf { it.arrived }?.current?.facility?.id)
