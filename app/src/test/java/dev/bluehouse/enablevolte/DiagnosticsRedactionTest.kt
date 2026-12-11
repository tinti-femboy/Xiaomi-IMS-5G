package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsRedactionTest {
    private fun scrub(text: String) = DiagnosticsRedaction.scrub(text)

    @Test
    fun namedIdentifiersAreRemoved() {
        assertEquals(
            "imsi=[redacted] and iccid: [redacted]",
            scrub("imsi=262011234567890 and iccid: 8949201234567890123"),
        )
        assertEquals("serialno=[redacted]", scrub("serialno=ABCD1234"))
        assertEquals("android_id: [redacted]", scrub("android_id: 9f8e7d6c5b4a3210"))
    }

    @Test
    fun cellIdentityFieldsAreRemovedButBandsAndChannelsStay() {
        val out = scrub("CellIdentityNr:{ mPci=123 mTac=45678 mNrArfcn=632628 mNci=1234567890 mBands=[78] mMcc=262 mMnc=01}")
        assertTrue(out.contains("mTac=[redacted]"))
        assertTrue(out.contains("mNci=[redacted]"))
        assertTrue(out.contains("mPci=123"))
        assertTrue(out.contains("mNrArfcn=632628"))
        assertTrue(out.contains("mBands=[78]"))
        assertTrue(out.contains("mMcc=262"))
    }

    @Test
    fun plainCellFieldsAndCoordinatesAreRemovedWhateverTheirSpelling() {
        assertEquals("ci=[redacted] tac: [redacted]", scrub("ci=1234567 tac: 4711"))
        assertEquals("eci=[redacted] lac=[redacted]", scrub("eci=0x1a2b3c lac=42"))
        assertEquals(
            "latitude=[redacted] longitude=[redacted]",
            scrub("latitude=52.5200 longitude=13.4050"),
        )
    }

    @Test
    fun wordsThatMerelyEndInACellFieldNameAreLeftAlone() {
        val text = "specific=1 pci=123 channel=632628 band=78 physical_cid_count=3"
        assertEquals(text, scrub(text))
    }

    @Test
    fun ipAddressesAreMasked() {
        assertEquals("from [ip] to [ip].", scrub("from 10.20.30.40 to 192.168.0.1."))
    }

    @Test
    fun versionStringsAreNotMistakenForAddresses() {
        val text = "OS2.0.1.0.UMCEUXM V14.0.4.0.TLCEUXM 1.2.3.4.5 999.1.1.1 MPSS.DE.3.1.1-00046"
        assertEquals(text, scrub(text))
    }

    @Test
    fun ipv6AddressesAreMaskedButClockTimesAndLogHeadersAreNot() {
        assertEquals(
            "addr [ipv6] at 23:32:07.123",
            scrub("addr 2a02:8071:1234:5678:abcd:ef01:2345:6789 at 23:32:07.123"),
        )
        assertEquals("via [ipv6]", scrub("via fe80::1ff:fe23:4567:890a"))
        val header = "12-10 23:32:07.123  4321  4321 W PrivilegeManager: Root shell startup failed"
        assertEquals(header, scrub(header))
    }

    @Test
    fun macAddressesAreMasked() {
        assertEquals("bssid [mac]", scrub("bssid a4:c3:f0:12:34:56"))
    }

    @Test
    fun numbersTheLengthOfAnImeiAreMaskedButShorterOnesStay() {
        assertEquals(
            "id [number] band 78 freq 3500000 mask 1099511627775",
            scrub("id 358240051111110 band 78 freq 3500000 mask 1099511627775"),
        )
        assertEquals("call [number] now", scrub("call +4917012345678 now"))
    }

    @Test
    fun anOrdinaryReportLineIsLeftAlone() {
        val line = "Data technology: LTE, shown as 5G NSA, NR state 3, NR available true, EN-DC available true"
        assertEquals(line, scrub(line))
        val config = "carrier_nr_availabilities_int_array = [1, 2]"
        assertEquals(config, scrub(config))
    }

    @Test
    fun identifierPropertiesAreRecognisedByName() {
        assertTrue(DiagnosticsRedaction.isIdentifierProperty("[ril.iccid.sim1]: [89490200001234567890]"))
        assertTrue(DiagnosticsRedaction.isIdentifierProperty("[persist.radio.imei]: [358240051111110]"))
        assertTrue(DiagnosticsRedaction.isIdentifierProperty("[ro.serialno]: [ABC]"))
        assertFalse(DiagnosticsRedaction.isIdentifierProperty("[gsm.version.baseband]: [MPSS.DE.3.1.1]"))
        assertFalse(DiagnosticsRedaction.isIdentifierProperty("[gsm.operator.numeric]: [26201,]"))
        assertFalse(DiagnosticsRedaction.isIdentifierProperty("not a property line"))
    }
}
