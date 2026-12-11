package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuShellTest {
    @Test
    fun aScriptRunsInTheSystemShellWithItsErrorsMergedAndNothingToReadFrom() {
        assertEquals(
            listOf("/system/bin/sh", "-c", "(cmd phone cc get-value -s 1) 2>&1 </dev/null"),
            ShizukuShell.script("cmd phone cc get-value -s 1"),
        )
    }

    @Test
    fun theAirplaneCycleSwitchesItOnWaitsAndSwitchesItOffInAGroupThatKeepsNoOutputOpen() {
        val script = ShizukuShell.airplaneCycleScript(10)
        assertEquals(
            "(cmd connectivity airplane-mode enable; sleep 10; cmd connectivity airplane-mode disable) >/dev/null 2>&1 </dev/null &",
            script,
        )
    }

    @Test
    fun theTimeAirplaneModeStaysOnIsKeptInsideSaneLimits() {
        assertTrue(ShizukuShell.airplaneCycleScript(1).contains("sleep ${ShizukuShell.MIN_AIRPLANE_SECONDS};"))
        assertTrue(ShizukuShell.airplaneCycleScript(500).contains("sleep ${ShizukuShell.MAX_AIRPLANE_SECONDS};"))
        assertTrue(ShizukuShell.airplaneCycleScript(-5).contains("sleep ${ShizukuShell.MIN_AIRPLANE_SECONDS};"))
    }
}
