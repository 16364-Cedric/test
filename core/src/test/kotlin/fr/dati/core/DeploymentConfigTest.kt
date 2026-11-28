package fr.dati.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeploymentConfigTest {
    @Test
    fun `parses a configuration link`() {
        val config = DeploymentConfig.fromQuery(
            "server=https%3A%2F%2Fdati.example%2F&token=abc123&name=Chlo%C3%A9+Petit" +
                "&contacts=%2B33612345678%2C06+12+34+56+78&checkin=30&prealarm=45&immobility=0&sensitivity=HIGH"
        )
        assertEquals("Chloé Petit", config.userName)
        assertEquals(listOf("+33612345678", "0612345678"), config.contacts)
        assertEquals(30, config.checkInMinutes)
        assertEquals(45, config.preAlarmSeconds)
        assertEquals(0, config.immobilitySeconds)
        assertEquals(FallSensitivity.HIGH, config.fallSensitivity)
        assertNull(config.fallDetection)
    }

    @Test
    fun `booleans accept french and numeric forms`() {
        val config = DeploymentConfig.fromMap(mapOf("fall" to "non", "call" to "1", "powersos" to "Oui"))
        assertEquals(false, config.fallDetection)
        assertEquals(true, config.callFirstContact)
        assertEquals(true, config.powerButtonSos)
    }

    @Test
    fun `keys of the former supervision server are ignored`() {
        assertTrue(DeploymentConfig.fromQuery("server=http%3A%2F%2Fevil.example&token=abc").isEmpty)
    }

    @Test
    fun `invalid values are refused`() {
        assertFailsWith<IllegalArgumentException> { DeploymentConfig.fromQuery("contacts=abc") }
        assertFailsWith<IllegalArgumentException> { DeploymentConfig.fromQuery("prealarm=3") }
        assertFailsWith<IllegalArgumentException> { DeploymentConfig.fromQuery("checkin=soon") }
        assertFailsWith<IllegalArgumentException> { DeploymentConfig.fromQuery("sensitivity=MAX") }
    }

    @Test
    fun `empty query gives an empty config`() {
        assertTrue(DeploymentConfig.fromQuery("").isEmpty)
        assertTrue(DeploymentConfig.fromMap(mapOf("name" to "  ")).isEmpty)
    }

    @Test
    fun `phone numbers are normalised`() {
        assertEquals("+33612345678", PhoneNumbers.normalize("+33 6.12-34 56 78"))
        assertNull(PhoneNumbers.normalize("12"))
        assertNull(PhoneNumbers.normalize("06 12 AB"))
    }

    @Test
    fun `reads both link forms`() {
        assertEquals("A", DeploymentConfig.fromLink("dati://config?name=A").userName)
        assertEquals("B", DeploymentConfig.fromLink(" https://dati.example/c#token=t2&name=B ").userName)
        assertFailsWith<IllegalArgumentException> { DeploymentConfig.fromLink("bonjour") }
    }

    @Test
    fun `reads verticality and battery threshold`() {
        val config = DeploymentConfig.fromQuery("verticality=30&battery=20&batterycritical=10")
        assertEquals(30, config.verticalitySeconds)
        assertEquals(20, config.batteryThresholdPercent)
        assertEquals(10, config.batteryCriticalPercent)
        assertFailsWith<IllegalArgumentException> { DeploymentConfig.fromQuery("battery=150") }
    }

    @Test
    fun `reads the admin password`() {
        assertEquals("s3cret!", DeploymentConfig.fromQuery("admin=s3cret%21").adminPassword)
        assertFailsWith<IllegalArgumentException> { DeploymentConfig.fromQuery("admin=12") }
    }

    @Test
    fun `reads a call number distinct from the sms contacts`() {
        val config = DeploymentConfig.fromQuery("contacts=%2B33612345678&call=oui&callnumber=04+50+00+00+00")
        assertEquals(listOf("+33612345678"), config.contacts)
        assertEquals(true, config.callFirstContact)
        assertEquals("0450000000", config.callNumber)
        val chain = DeploymentConfig.fromQuery("callnumber=0611111111&callnumber2=0622222222&callnumber3=0633333333")
        assertEquals(listOf("0611111111", "0622222222", "0633333333"), listOf(chain.callNumber, chain.callNumber2, chain.callNumber3))
        assertEquals(true, DeploymentConfig.fromQuery("shiftsms=oui").shiftSms)
        assertFailsWith<IllegalArgumentException> { DeploymentConfig.fromQuery("callnumber=abc") }
    }
}
