package dev.bluehouse.enablevolte

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioPropertyFilterTest {
    private fun kept(line: String) = RadioPropertyFilter.RADIO_PROPERTY.containsMatchIn(line)

    @Test
    fun theLinesThePixelReportsAlwaysHadAreStillKept() {
        assertTrue(kept("[gsm.version.baseband]: [g5400b-123]"))
        assertTrue(kept("[gsm.operator.numeric]: [26201]"))
        assertTrue(kept("[persist.radio.is_vonr_enabled_0]: [true]"))
        assertTrue(kept("[persist.vendor.radio.something]: [1]"))
        assertTrue(kept("[vendor.ril.modem.cfg.carrier_id]: [1]"))
        assertTrue(kept("[ro.baseband]: [unknown]"))
        assertTrue(kept("[ril.data.roaming]: [0]"))
    }

    @Test
    fun theXiaomiRomAndQualcommImsSettingsAreKept() {
        assertTrue(kept("[ro.miui.region]: [DE]"))
        assertTrue(kept("[ro.miui.ui.version.name]: [V14]"))
        assertTrue(kept("[ro.mi.os.version.name]: [OS1.0]"))
        assertTrue(kept("[ro.product.mod_device]: [cupid_global]"))
        assertTrue(kept("[persist.vendor.ims.something]: [1]"))
        assertTrue(kept("[ro.telephony.default_network]: [33,33]"))
    }

    @Test
    fun unrelatedAndIdentifyingPropertiesAreNotKept() {
        assertFalse(kept("[ro.serialno]: [abc123]"))
        assertFalse(kept("[ro.boot.serialno]: [abc123]"))
        assertFalse(kept("[ro.build.fingerprint]: [Xiaomi/cupid_global/cupid:14/...]"))
        assertFalse(kept("[persist.sys.timezone]: [Europe/Berlin]"))
        assertFalse(kept("[net.hostname]: [Xiaomi-12]"))
        assertFalse(kept("[ro.miui.cust_variant]: [eu]"))
    }

    @Test
    fun aPropertyNameMustStartTheLine() {
        assertFalse(kept("[x]: [ro.miui.region]"))
        assertFalse(kept("something [ro.miui.region]: [DE]"))
    }
}
