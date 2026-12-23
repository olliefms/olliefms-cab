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

private val Trailer.known get() = "trailerId" in ref

// One hooked by its number has an id once the server has it.
private fun Trailer.named(other: Trailer) = !(known && other.known) && unit.equals(other.unit, ignoreCase = true)

/** The trailers on the truck once [action] is done. */
internal fun List<Trailer>.with(action: Action): List<Trailer> = when (action) {
    // With an owner given it may be another owner's of the same number: the server knows.
    is Action.Hook -> action.trailer.let { t -> if (any { it.ref == t.ref || "ownerName" !in t.ref && it.named(t) }) this else this + t }
    is Action.Drop -> {
        val exact = indexOfFirst { it.ref == action.trailer.ref }
        // The last, since one hooked later stands behind.
        val at = if (exact >= 0) exact else indexOfLast(action.trailer::named)
        filterIndexed { i, _ -> i != at }
    }
    else -> this
}
