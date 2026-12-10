package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CarrierProfilesTest {
    @Test
    fun telekomDeutschlandIsRecognisedByBothCodes() {
        assertSame(CarrierProfiles.TELEKOM_DE, CarrierProfiles.forPlmn("26201"))
        assertSame(CarrierProfiles.TELEKOM_DE, CarrierProfiles.forPlmn("26206"))
        assertSame(CarrierProfiles.TELEKOM_DE, CarrierProfiles.forPlmn(" 26201 "))
    }

    @Test
    fun otherGermanOperatorsAndJunkGetNoProfile() {
        assertNull(CarrierProfiles.forPlmn("26202"))
        assertNull(CarrierProfiles.forPlmn("26203"))
        assertNull(CarrierProfiles.forPlmn("262"))
        assertNull(CarrierProfiles.forPlmn(""))
        assertNull(CarrierProfiles.forPlmn(null))
    }

    @Test
    fun theRegisteredNetworkWinsOverTheSimsHomeNetwork() {
        // A foreign SIM roaming on Telekom is on Telekom's network.
        assertSame(CarrierProfiles.TELEKOM_DE, CarrierProfiles.forNetworks("26201", "20801"))
        // A Telekom SIM that is registered nowhere known still gets its own profile.
        assertSame(CarrierProfiles.TELEKOM_DE, CarrierProfiles.forNetworks(null, "26201"))
        assertSame(CarrierProfiles.TELEKOM_DE, CarrierProfiles.forNetworks("26202", "26201"))
        assertNull(CarrierProfiles.forNetworks("26202", "26202"))
    }

    @Test
    fun theTelekomProfileDescribesTheNetworkSideLimit() {
        assertEquals("DE", CarrierProfiles.TELEKOM_DE.country)
        assertEquals(true, CarrierProfiles.TELEKOM_DE.consumerSa)
        val note = CarrierProfiles.TELEKOM_DE.networkNote
        assertTrue(note.contains("5G+ Ultra"))
        assertTrue(note.contains("supported-device list"))
        assertTrue(note.contains("cannot book the option"))
    }
}
