package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportSelfTestTest {
    private val name = "com.android.internal.telephony.ICarrierConfigLoader"

    private fun whole(text: String? = name) = TransportSelfTest.RawReply(4 + 2 * ((text?.length ?: 0) + 1), text)

    @Test
    fun anEmptyReplyThroughTheRouteMeansTheRouteDropsReplies() {
        assertEquals(
            TransportSelfTest.Finding.FORWARDING_DROPS_REPLIES,
            TransportSelfTest.reading(TransportSelfTest.RawReply(0, null), name, null),
        )
    }

    @Test
    fun aWholeReplyWithAnEmptyTypedAnswerPointsAtTheServiceNotTheRoute() {
        assertEquals(TransportSelfTest.Finding.SERVICE_ANSWERS_NOTHING, TransportSelfTest.reading(whole(), name, false))
    }

    @Test
    fun aWholeReplyWithContentMeansTheRouteWorks() {
        assertEquals(TransportSelfTest.Finding.FORWARDING_WORKS, TransportSelfTest.reading(whole(), name, true))
    }

    @Test
    fun theDirectNameIsOnlyComparedWhenTheDirectCallAnswered() {
        assertEquals(TransportSelfTest.Finding.FORWARDING_WORKS, TransportSelfTest.reading(whole(), null, true))
        assertEquals(TransportSelfTest.Finding.UNDECIDED, TransportSelfTest.reading(whole("other.Interface"), name, true))
    }

    @Test
    fun withoutAWrappedReplyOrATypedAnswerNothingIsConcluded() {
        assertEquals(TransportSelfTest.Finding.UNDECIDED, TransportSelfTest.reading(null, name, true))
        assertEquals(TransportSelfTest.Finding.UNDECIDED, TransportSelfTest.reading(whole(), name, null))
        assertEquals(TransportSelfTest.Finding.UNDECIDED, TransportSelfTest.reading(whole(null), name, true))
    }

    @Test
    fun eachFindingHasAnExplanationAndTheShellSectionsAreMentionedWhereTheRouteFails() {
        TransportSelfTest.Finding.values().forEach { assertTrue(TransportSelfTest.explain(it).isNotBlank()) }
        assertTrue(TransportSelfTest.explain(TransportSelfTest.Finding.FORWARDING_DROPS_REPLIES).contains("Shizuku shell sections"))
    }

    @Test
    fun aRawReplyDescribesItselfForTheReport() {
        assertEquals("an EMPTY reply (0 bytes)", TransportSelfTest.RawReply(0, null).describe())
        assertEquals("12 bytes, \"abc\"", TransportSelfTest.RawReply(12, "abc").describe())
        assertEquals("8 bytes that are not a name", TransportSelfTest.RawReply(8, null).describe())
    }
}
