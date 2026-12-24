package org.olliefms.cab.core

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import org.olliefms.sdk.models.TripChange
import org.olliefms.sdk.models.TripChangeValue
import org.olliefms.sdk.models.TripToConfirm
import org.olliefms.sdk.models.TripToConfirmDriver

class TripNewsTest {
    private val now = Instant.parse("2026-12-23T18:00:00Z")

    private fun text(text: String?) = TripChangeValue(text, null, null, null, null)
    private fun time(start: String?, end: String? = null, zone: String? = "America/Chicago", kind: String = "appointment") = TripChangeValue(null, start, end, zone, kind)
    private fun change(what: String, was: TripChangeValue?, is_: TripChangeValue?, stop: String? = "Tolliver Foods", type: String? = "delivery") =
        TripChange(what, stop?.let { "s" }, stop, type.takeIf { stop != null }, was, is_)
    private fun item(what: String, vararg changes: TripChange, driver: String = "Dale Harris", version: Long = 2) =
        TripToConfirm("t", "4471", TripToConfirmDriver(driver, driver), version, what, "2026-12-23T17:00:00Z", changes.toList())
    private fun one(change: TripChange) = CabState(unconfirmed = listOf(item("changed", change))).news(now).single().changes.single()

    @Test
    fun `an appointment reads as a driver says it, each side on its own clock`() {
        assertEquals(
            Changed("Tolliver Foods, appointment", "3:30 PM", "Thu 8:00 AM to Thu 10:00 AM"),
            one(change("appointment", time("2026-12-23T15:30:00-06:00"), time("2026-12-24T08:00:00-05:00", "2026-12-24T10:00:00-05:00", "America/New_York"))),
        )
        // Alike but for how it is booked, the clock, or what does not fit.
        val eight = "2026-12-24T08:00:00-06:00"
        assertEquals(Changed("Tolliver Foods, appointment", "To be scheduled, Thu 8:00 AM", "Thu 8:00 AM"), one(change("appointment", time(eight, kind = "to_schedule"), time(eight))))
        assertEquals(
            Changed("Tolliver Foods, appointment", "Thu 8:00 AM CST", "Thu 8:00 AM EST"),
            one(change("appointment", time(eight), time("2026-12-24T08:00:00-05:00", zone = "America/New_York"))),
        )
        assertEquals(Changed("Driver notes", null, "Long"), one(change("trip_notes", text("Long"), text("Long"), stop = null)))
        assertEquals("Not set", one(change("appointment", time(null), time(null, kind = "fcfs"))).was)
        assertEquals("FCFS", one(change("appointment", time(null), time(null, kind = "fcfs"))).now)
        // A zone the server does not know any more: the time's own offset.
        assertEquals("3:30 PM", one(change("appointment", time("2026-12-23T15:30:00-06:00", zone = null), null)).was)
        assertEquals("None", one(change("appointment", time("2026-12-23T15:30:00-06:00", zone = null), null)).now)
    }

    @Test
    fun `other changes name what they are about`() {
        assertEquals(Changed("Trailers", "5312", "None"), one(change("trailers", text("5312"), text(""), stop = null)))
        assertEquals(Changed("Driver notes", "None", "Call at the gate"), one(change("trip_notes", null, text("Call at the gate"), stop = null)))
        assertEquals(Changed("Tolliver Foods, delivery number", "881", "882"), one(change("reference", text("881"), text("882"))))
        assertEquals(Changed("Tolliver Foods, service type", "Drop", "Live unload"), one(change("service_type", text("drop"), text("live_unload"))))
        assertEquals(
            Changed("Fuel added", null, "Tolliver Foods\nMemphis, TN"),
            one(change("stop_added", null, TripChangeValue("Memphis, TN", null, null, "America/Chicago", null), type = "fuel")),
        )
        assertEquals(Changed("Delivery removed", "Tolliver Foods\nMemphis, TN", null), one(change("stop_removed", text("Memphis, TN"), null)))
    }

    @Test
    fun `drivers with the same to confirm share it, and one who knows more has their own`() {
        val truck = change("truck", text("101"), text("102"), stop = null)
        fun state(vararg items: TripToConfirm) = CabState(unconfirmed = items.toList()).news(now)
        assertEquals(listOf(2), state(item("changed", truck), item("changed", truck, driver = "Ana Ruiz")).map { it.drivers.size })
        assertEquals(listOf(1, 1), state(item("changed", truck), item("changed", change("truck", text("99"), text("102"), stop = null), driver = "Ana Ruiz")).map { it.drivers.size })
        assertEquals(listOf("Trip 4471 canceled"), state(item("cancelled")).map { it.title })
        // Nothing to show is nothing to say yes to.
        assertEquals(emptyList(), state(item("changed"), item("something_new")))
    }

    @Test
    fun `a button says whose it is unless only one driver can press it`() {
        val gone = item("cancelled")
        val mate = item("cancelled", driver = "Dora Harris")
        fun names(items: List<TripToConfirm>, vararg seated: String) =
            CabState(TabletSelf(roster = seated.map { TabletSelf.Seated(it, it) }), unconfirmed = items).news(now).flatMap { n -> n.drivers.map(n::sayer) }
        assertEquals(listOf(null), names(listOf(gone), "Dale Harris"))
        assertEquals(listOf("D. Harris"), names(listOf(gone), "Ana Ruiz"))
        assertEquals(listOf("D. Harris"), names(listOf(gone), "Dale Harris", "Ana Ruiz"))
        assertEquals(listOf("Dale Harris", "Dora Harris"), names(listOf(gone, mate), "Dale Harris"))
    }

    @Test
    fun `the notification says it too`() {
        assertEquals("OllieFMS Cab" to "Trip 4471 canceled", summary(CabState(unconfirmed = listOf(item("cancelled"))), now))
    }
}
