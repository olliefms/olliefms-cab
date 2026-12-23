package org.olliefms.cab.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class MotionTest {
    @Test
    fun `locks at 5 mph and unlocks after 30 seconds stopped`() {
        val gate = MotionGate()
        assertFalse(gate.fix(4.9, 0.seconds))
        assertTrue(gate.fix(5.0, 1.seconds))
        assertTrue(gate.fix(0.0, 10.seconds))
        assertTrue(gate.fix(0.0, 39.seconds))
        assertFalse(gate.fix(0.0, 40.seconds))
    }

    @Test
    fun `creeping in traffic starts the wait again`() {
        val gate = MotionGate()
        gate.fix(30.0, 0.seconds)
        gate.fix(0.0, 10.seconds)
        gate.fix(4.0, 35.seconds)
        gate.fix(0.0, 36.seconds)
        assertTrue(gate.fix(0.0, 60.seconds))
        assertFalse(gate.fix(0.0, 66.seconds))
    }

    @Test
    fun `losing the GPS keeps it locked until the driver says parked`() {
        val gate = MotionGate()
        gate.fix(60.0, 0.seconds)
        // One slow fix, as on entering a tunnel, is not a stop.
        gate.fix(0.0, 0.seconds)
        assertTrue(gate.fix(null, 2.minutes) && !gate.lost(2.minutes))
        assertTrue(gate.tick(5.minutes) && gate.lost(5.minutes))
        gate.park()
        assertFalse(gate.tick(6.minutes) || gate.lost(6.minutes))
        assertTrue(gate.fix(60.0, 7.minutes))
    }

    @Test
    fun `a restart on the road stays locked until the truck is seen to stand`() {
        val gate = MotionGate(driving = true)
        assertTrue(gate.tick(100.seconds) && !gate.lost(100.seconds))
        gate.fix(0.0, 110.seconds)
        assertFalse(gate.fix(0.0, 140.seconds))
    }

    @Test
    fun `asks the GPS often enough for the pace in force`() {
        val less = TabletChoices()
        assertEquals(5.seconds, LocationPlan.sense(null, false, less))
        assertEquals(5.seconds, LocationPlan.sense(1.minutes, false, less))
        assertEquals(60.seconds, LocationPlan.sense(2.minutes, false, less))
        assertEquals(5.seconds, LocationPlan.sense(2.minutes, true, less))
        assertEquals(5.seconds, LocationPlan.sense(2.minutes, false, TabletChoices(locationOffCharger = "normal")))
    }

    @Test
    fun `fixes a little early or late do not slow the pace`() {
        val plan = LocationPlan()
        val at = (0..120).map { (it * 5_000L + if (it % 3 == 0 && it > 0) -40 else 40).milliseconds }
        assertEquals(41, at.count { plan.keep(it, true, null, TabletChoices()) })
    }

    private fun kept(choices: TabletChoices, off: Boolean, until: Int, step: Int = 60, driving: (Int) -> Boolean): List<Int> {
        val plan = LocationPlan()
        return (0..until step step).filter { plan.keep(it.seconds, driving(it), if (off) 10.minutes else null, choices) }
    }

    @Test
    fun `a stop is told when it starts, twice in the first minutes, and when it ends`() {
        val times = kept(TabletChoices(), off = false, until = 1260, step = 5) { it in 60..<1200 == false }
        assertEquals(listOf(60, 185, 260, 560, 860, 1160, 1200), times.filter { it in 60..1200 })
    }

    @Test
    fun `a rough fix counts only when no good one has come lately`() {
        val fixes = FixCheck()
        assertTrue(fixes.believe(200.0, 0.seconds))
        assertTrue(fixes.believe(8.0, 10.seconds))
        assertFalse(fixes.believe(130.0, 15.seconds))
        assertFalse(fixes.believe(290.0, 70.seconds))
        assertTrue(fixes.believe(null, 75.seconds))
        assertTrue(fixes.believe(290.0, 90.seconds))
        assertFalse(fixes.believe(1_500.0, 95.seconds))
        // A poor receiver is not held to one lucky fix.
        assertTrue(fixes.believe(45.0, 100.seconds))
        assertTrue(fixes.believe(60.0, 105.seconds))
        assertFalse(fixes.believe(200.0, 110.seconds))
    }

    @Test
    fun `off the charger the company's choice sets the pace`() {
        val less = kept(TabletChoices(), off = true, until = 3000) { it < 660 || it >= 2940 }
        assertEquals(listOf(0, 60, 360, 660, 840, 900, 2700, 2940, 3000), less)
        assertEquals(4, kept(TabletChoices(locationOffCharger = "normal", locationSeconds = 20), off = true, until = 60, step = 5) { true }.size)
        assertTrue(kept(TabletChoices(locationOffCharger = "paused"), off = true, until = 600) { true }.isEmpty())
    }

    @Test
    fun `a short loss of power changes nothing`() {
        val plan = LocationPlan()
        val paused = TabletChoices(locationOffCharger = "paused")
        assertTrue(plan.keep(0.seconds, true, 119.seconds, paused))
        assertFalse(plan.keep(20.seconds, true, 2.minutes, paused))
        assertTrue(plan.keep(25.seconds, true, null, paused))
    }
}
