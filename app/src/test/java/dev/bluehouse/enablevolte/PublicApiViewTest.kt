package dev.bluehouse.enablevolte

import android.telephony.TelephonyDisplayInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class PublicApiViewTest {
    @Test
    fun networkTypesAreNamedAsAndroidNamesThem() {
        assertEquals("NR (20)", PublicApiView.networkTypeName(20))
        assertEquals("LTE (13)", PublicApiView.networkTypeName(13))
        assertEquals("UNKNOWN (0)", PublicApiView.networkTypeName(0))
        assertEquals("type 99", PublicApiView.networkTypeName(99))
        assertEquals("type -1", PublicApiView.networkTypeName(-1))
    }

    @Test
    fun theDisplayOverrideIsNamed() {
        assertEquals("NONE", PublicApiView.overrideName(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE))
        assertEquals("NR_NSA", PublicApiView.overrideName(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA))
        assertEquals("NR_ADVANCED", PublicApiView.overrideName(TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED))
        assertEquals("override 42", PublicApiView.overrideName(42))
    }

    @Test
    fun nrAsTheDataNetworkTypeIsStandalone() {
        assertEquals("5G standalone (NR)", PublicApiView.summarise(20, null))
        assertEquals("5G standalone (NR)", PublicApiView.summarise(20, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE))
    }

    @Test
    fun lteWithAnNrOverrideIsNonStandalone() {
        val nsa = "5G non-standalone (LTE anchor with NR)"
        assertEquals(nsa, PublicApiView.summarise(13, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA))
        assertEquals(nsa, PublicApiView.summarise(13, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED))
        assertEquals(nsa, PublicApiView.summarise(19, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA))
    }

    @Test
    fun lteWithoutAnNrOverrideIsLteAndAMissingOverrideIsSaidSo() {
        assertEquals("LTE only", PublicApiView.summarise(13, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE))
        assertEquals("LTE only", PublicApiView.summarise(13, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA))
        assertEquals("LTE (display override not read)", PublicApiView.summarise(13, null))
    }

    @Test
    fun otherTechnologiesAndNoNetworkAreNamedPlainly() {
        assertEquals("no data network", PublicApiView.summarise(0, null))
        assertEquals("UMTS (3)", PublicApiView.summarise(3, null))
    }
}
