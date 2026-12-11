package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkTypeMasksTest {
    @Test
    fun theBitsAreThePlatformsOwn() {
        // TelephonyManager.NETWORK_TYPE_BITMASK_LTE is 1 << 12, _LTE_CA is 1 << 18 and _NR is 1 << 19.
        assertEquals(4_096L, NetworkTypeMasks.LTE)
        assertEquals(262_144L, NetworkTypeMasks.LTE_CA)
        assertEquals(524_288L, NetworkTypeMasks.NR)
    }

    @Test
    fun theTextCmdPhonePrintedOnTheXiaomi12BecomesItsMask() {
        val mask = NetworkTypeMasks.parse("LTE|LTE_CA|NR")
        assertEquals(NetworkTypeMasks.LTE or NetworkTypeMasks.LTE_CA or NetworkTypeMasks.NR, mask)
    }

    @Test
    fun aMaskPrintsBackAsTheSameTextInTheOrderOfTheNetworkTypes() {
        val mask = NetworkTypeMasks.LTE or NetworkTypeMasks.LTE_CA or NetworkTypeMasks.NR
        assertEquals("LTE|LTE_CA|NR", NetworkTypeMasks.names(mask))
        assertEquals("NR", NetworkTypeMasks.names(NetworkTypeMasks.NR))
    }

    @Test
    fun everyKnownTypeSurvivesAParseOfItsOwnName() {
        for (type in 1..20) {
            val mask = NetworkTypeMasks.bit(type)
            assertEquals("type $type", mask, NetworkTypeMasks.parse(NetworkTypeMasks.names(mask)))
        }
    }

    @Test
    fun aWholeFamilyOfTypesRoundTrips() {
        val everything = (1..20).fold(0L) { all, type -> all or NetworkTypeMasks.bit(type) }
        assertEquals(everything, NetworkTypeMasks.parse(NetworkTypeMasks.names(everything)))
    }

    @Test
    fun namesWithSpacesInThemAreUnderstood() {
        val mask = NetworkTypeMasks.parse("GSM|UMTS|CDMA - EvDo rev. A|LTE")
        assertEquals(
            NetworkTypeMasks.bit(16) or NetworkTypeMasks.bit(3) or NetworkTypeMasks.bit(6) or NetworkTypeMasks.LTE,
            mask,
        )
    }

    @Test
    fun textThatIsNotAListOfKnownTypesIsNeverTurnedIntoAMask() {
        assertNull(NetworkTypeMasks.parse(""))
        assertNull(NetworkTypeMasks.parse("   "))
        assertNull(NetworkTypeMasks.parse("UNKNOWN"))
        assertNull(NetworkTypeMasks.parse("LTE|WARP"))
        assertNull(NetworkTypeMasks.parse("cc: Permission denied."))
        assertNull(NetworkTypeMasks.parse("LTE||NR"))
    }

    @Test
    fun aMaskWithNothingKnownInItPrintsUnknown() {
        assertEquals("UNKNOWN", NetworkTypeMasks.names(0L))
    }

    @Test
    fun theBinaryArgumentIsWhatCmdPhoneParsesInBaseTwo() {
        val mask = NetworkTypeMasks.LTE or NetworkTypeMasks.LTE_CA or NetworkTypeMasks.NR
        val text = NetworkTypeMasks.binary(mask)
        assertTrue(text.all { it == '0' || it == '1' })
        assertEquals(mask, java.lang.Long.parseLong(text, 2))
        assertEquals("10000000000000000000", NetworkTypeMasks.binary(NetworkTypeMasks.NR))
    }

    @Test
    fun onlyAMaskWithNothingButFiveGIsFiveGOnly() {
        assertTrue(NetworkTypeMasks.isNrOnly(NetworkTypeMasks.NR))
        assertFalse(NetworkTypeMasks.isNrOnly(NetworkTypeMasks.NR or NetworkTypeMasks.LTE))
        assertFalse(NetworkTypeMasks.isNrOnly(NetworkTypeMasks.LTE))
        assertFalse(NetworkTypeMasks.isNrOnly(0L))
    }

    @Test
    fun theAllowsChecksLookAtTheirOwnBitOnly() {
        val lteAndNr = NetworkTypeMasks.LTE or NetworkTypeMasks.NR
        assertTrue(NetworkTypeMasks.allowsNr(lteAndNr))
        assertTrue(NetworkTypeMasks.allowsLte(lteAndNr))
        assertFalse(NetworkTypeMasks.allowsNr(NetworkTypeMasks.LTE_CA))
        assertFalse(NetworkTypeMasks.allowsLte(NetworkTypeMasks.NR))
    }
}
