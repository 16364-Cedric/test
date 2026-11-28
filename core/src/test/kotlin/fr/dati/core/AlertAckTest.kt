package fr.dati.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AlertAckTest {
    @Test
    fun `recognises acknowledgement replies`() {
        assertTrue(AlertAck.isAck("OK"))
        assertTrue(AlertAck.isAck("  ok, j'arrive"))
        assertTrue(AlertAck.isAck("Pris !"))
        assertTrue(AlertAck.isAck("Oui"))
        assertFalse(AlertAck.isAck("Tu es où ?"))
        assertFalse(AlertAck.isAck("okay"))
        assertFalse(AlertAck.isAck(""))
    }

    @Test
    fun `matches numbers written differently`() {
        assertTrue(AlertAck.sameNumber("+33612345678", "0612345678"))
        assertTrue(AlertAck.sameNumber("06 12 34 56 78", "+33 6 12 34 56 78"))
        assertFalse(AlertAck.sameNumber("+33612345678", "0612345679"))
        assertFalse(AlertAck.sameNumber("123", "123"))
    }
}

class CallCascadeTest {
    @Test
    fun `calls each number in turn until stopped`() {
        val cascade = CallCascade(listOf("A", "B"), retryMs = 100, maxCalls = 3)
        assertEquals("A", cascade.next(0, inCall = false))
        assertNull(cascade.next(50, inCall = false))
        assertEquals("B", cascade.next(100, inCall = false))
        assertEquals("A", cascade.next(200, inCall = false))
        assertNull(cascade.next(300, inCall = false)) // limite atteinte
    }

    @Test
    fun `an ongoing call postpones the next one`() {
        val cascade = CallCascade(listOf("A", "B"), retryMs = 100)
        assertEquals("A", cascade.next(0, inCall = false))
        assertNull(cascade.next(100, inCall = true))
        assertNull(cascade.next(150, inCall = false))
        assertEquals("B", cascade.next(200, inCall = false))
    }

    @Test
    fun `stop ends the cascade`() {
        val cascade = CallCascade(listOf("A", "B"), retryMs = 100)
        cascade.next(0, inCall = false)
        cascade.stop()
        assertNull(cascade.next(500, inCall = false))
        assertEquals(1, cascade.callsPlaced)
    }
}

class ShiftWatchTest {
    @Test
    fun `signals end then overdue once each`() {
        val watch = ShiftWatch(endAtMs = 1_000, overdueAfterMs = 500)
        assertNull(watch.tick(999))
        assertEquals(ShiftWatch.Event.END_REACHED, watch.tick(1_000))
        assertNull(watch.tick(1_200))
        assertEquals(ShiftWatch.Event.OVERDUE, watch.tick(1_500))
        assertNull(watch.tick(9_000))
    }
}
