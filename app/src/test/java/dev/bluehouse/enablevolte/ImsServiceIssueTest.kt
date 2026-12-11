package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImsServiceIssueTest {
    @Test
    fun aSimInServiceLeavesTheOtherChecksToRun() {
        assertNull(SubscriptionModer.serviceIssue(inService = true, tensorPixel = false))
        assertNull(SubscriptionModer.serviceIssue(inService = true, tensorPixel = true))
    }

    @Test
    fun aSimOutOfServiceIsNoServiceOnEveryPhone() {
        assertEquals(
            SubscriptionModer.ImsIssue.NO_CELLULAR_SERVICE,
            SubscriptionModer.serviceIssue(inService = false, tensorPixel = false),
        )
        assertEquals(
            SubscriptionModer.ImsIssue.NO_CELLULAR_SERVICE,
            SubscriptionModer.serviceIssue(inService = false, tensorPixel = true),
        )
    }

    @Test
    fun anUnreadableStateIsNotReportedAsNoServiceOnPhonesOtherThanPixels() {
        assertEquals(
            SubscriptionModer.ImsIssue.STATUS_UNAVAILABLE,
            SubscriptionModer.serviceIssue(inService = null, tensorPixel = false),
        )
    }

    @Test
    fun pixelsKeepTheirOldWordingForAnUnreadableState() {
        assertEquals(
            SubscriptionModer.ImsIssue.NO_CELLULAR_SERVICE,
            SubscriptionModer.serviceIssue(inService = null, tensorPixel = true),
        )
    }
}
