package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FiveGSettingsResultTest {
    private fun result(
        volte: Boolean = true,
        vonr: Boolean? = true,
        nrModes: Boolean = true,
        keys: Int? = 800,
    ) = SubscriptionModer.FiveGSettingsResult(
        volte = volte,
        vonr = vonr,
        nrModes = nrModes,
        ltePlusIcon = true,
        lteCa = null,
        configKeys = keys,
    )

    @Test
    fun aReadBackIsReadableOnlyWhenTheConfigurationHadRealContent() {
        assertTrue(result(keys = 800).readable)
        assertFalse(result(keys = 0).readable)
        assertFalse(result(keys = null).readable)
    }

    @Test
    fun theRouteAReadBackCameThroughIsKeptOnlyWhenItWasNotTheUsualOne() {
        assertNull(result().readVia)
        assertEquals("the Shizuku shell", result().copy(readVia = "the Shizuku shell").readVia)
    }

    @Test
    fun anUnreadableNetworkTypePolicyIsOffByDefaultAndKeptWhenSet() {
        assertFalse(result().networkTypesUnreadable)
        assertTrue(result().copy(networkTypesUnreadable = true).networkTypesUnreadable)
    }

    @Test
    fun theChangeIsSettledWhenEverythingItSetReadsBackAsSet() {
        assertTrue(result().settled)
        assertTrue(result(vonr = null).settled)
        assertFalse(result(volte = false).settled)
        assertFalse(result(vonr = false).settled)
        assertFalse(result(nrModes = false).settled)
    }
}
