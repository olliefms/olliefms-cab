package org.olliefms.cab.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class MotionTest {
    @Test
    fun `locks at 5 mph and unlocks after 30 seconds stopped`() {
        val gate = MotionGate()
        assertFalse(gate.fix(4.9, 0.seconds))
        assertTrue(gate.fix(5.0, 1.seconds))
        assertTrue(gate.fix(0.0, 10.seconds))
        assertTrue(gate.tick(39.seconds))
        assertFalse(gate.tick(40.seconds))
    }

    @Test
    fun `creeping in traffic starts the wait again`() {
        val gate = MotionGate()
        gate.fix(30.0, 0.seconds)
        gate.fix(0.0, 10.seconds)
        gate.fix(4.0, 35.seconds)
        gate.fix(0.0, 36.seconds)
        assertTrue(gate.tick(60.seconds))
        assertFalse(gate.tick(66.seconds))
    }

    @Test
    fun `a tunnel keeps it locked, a long loss of signal does not`() {
        val gate = MotionGate()
        gate.fix(60.0, 0.seconds)
        assertTrue(gate.fix(null, 2.minutes))
        assertFalse(gate.tick(5.minutes))
    }

    private fun kept(choices: TabletChoices, off: Boolean, until: Int, step: Int = 60, driving: (Int) -> Boolean): List<Int> {
        val plan = LocationPlan()
        return (0..until step step).filter { plan.keep(it.seconds, driving(it), if (off) 10.minutes else null, choices) }
    }

    @Test
    fun `a stop is told when it starts, three minutes in, and when it ends`() {
        val times = kept(TabletChoices(), off = false, until = 1260) { it < 60 || it >= 1200 }
        assertEquals(listOf(0, 60, 240, 540, 840, 1140, 1200, 1260), times)
    }

    @Test
    fun `off the charger the company's choice sets the pace`() {
        val less = kept(TabletChoices(), off = true, until = 3000) { it < 660 || it >= 2940 }
        assertEquals(listOf(0, 60, 360, 660, 840, 2640, 2940, 3000), less)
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
