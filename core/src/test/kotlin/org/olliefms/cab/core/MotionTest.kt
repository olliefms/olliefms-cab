package org.olliefms.cab.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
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

    @Test
    fun `location pauses off the charger only when the company says so`() {
        assertEquals(LocationPlan.DRIVING, LocationPlan.every(true, null, true))
        assertEquals(LocationPlan.PARKED, LocationPlan.every(false, null, true))
        assertEquals(LocationPlan.DRIVING, LocationPlan.every(true, 1.minutes, true))
        assertNull(LocationPlan.every(true, 2.minutes, true))
        assertEquals(LocationPlan.PARKED, LocationPlan.every(false, 9.minutes, false))
    }
}
