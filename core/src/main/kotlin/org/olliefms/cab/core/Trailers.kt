package org.olliefms.cab.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.olliefms.sdk.models.AvailableTrailer
import org.olliefms.sdk.models.EquipmentTrailer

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

/** Leaves [trailer] at the stop the truck is at, or at no place known when it is between stops. */
fun drop(trailer: Trailer, now: TripNow?) = Action.Drop(trailer, now?.takeIf { it.arrived }?.current?.facility?.id)

// One hooked by its number has an id once the server has it.
private fun Trailer.same(other: Trailer): Boolean =
    if ("trailerId" in ref && "trailerId" in other.ref) ref == other.ref else unit.equals(other.unit, ignoreCase = true)

/** The trailers on the truck once [action] is done. */
internal fun List<Trailer>.with(action: Action): List<Trailer> = when (action) {
    is Action.Hook -> if (any(action.trailer::same)) this else this + action.trailer
    is Action.Drop -> filterNot(action.trailer::same)
    else -> this
}
