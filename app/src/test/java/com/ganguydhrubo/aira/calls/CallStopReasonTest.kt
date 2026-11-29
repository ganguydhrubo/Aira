package com.ganguydhrubo.aira.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallStopReasonTest {
    @Test fun closingMediaAfterTakeoverDoesNotReplaceHistoryOutcome() {
        val stop = CallStopReason()
        val takeover = "The AI was stopped and the call was handed to the system dialer"
        assertTrue(stop.record(takeover))
        assertFalse(stop.record("The AI audio connection failed, the phone is left to the system"))
        stop.refine("The AI call time limit was reached", "Time limit reached, Android hung up")
        assertEquals(takeover, stop.value)
    }

    @Test fun aGenuineMediaFailureStaysRecordedWhenCallLaterEnds() {
        val stop = CallStopReason()
        val mediaFailure = "The AI audio connection failed, the phone is left to the system"
        assertTrue(stop.record(mediaFailure))
        assertFalse(stop.record("The call has ended"))
        assertEquals(mediaFailure, stop.value)
    }

    @Test fun timeoutMayBeRefinedWithItsOwnTelecomResult() {
        val stop = CallStopReason()
        val timeout = "The AI call time limit was reached"
        assertTrue(stop.record(timeout))
        stop.refine(timeout, "Time limit reached, Android hung up")
        assertEquals("Time limit reached, Android hung up", stop.value)
    }
}
