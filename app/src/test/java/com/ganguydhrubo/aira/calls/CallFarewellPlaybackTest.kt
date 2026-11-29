package com.ganguydhrubo.aira.calls

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallFarewellPlaybackTest {
    @Test fun naturalClosingCanFinishWithoutACallerFarewellButOnlyAfterPlayback() {
        val turn = CallFarewellPlayback()
        turn.afterPairedFlush()
        turn.callerFinal("The time and address are clear, okay", complete = true)
        turn.assistantFinal("Wednesday at two in the afternoon, noted. That's all for now.")
        assertNull(turn.takeFence())
        turn.audioStarted()
        turn.audio(4_800)
        turn.audioEnded()
        val fence = checkNotNull(turn.takeFence())
        assertFalse(fence.explicit)
        assertFalse(fence.reached(2, 4_800, 480, 2_879, fresh = true, routed = true))
        assertFalse(fence.reached(0, 4_800, 480, 2_880, fresh = true, routed = true))
        assertFalse(fence.reached(2, 4_800, 480, 2_880, fresh = false, routed = true))
        assertFalse(fence.reached(2, 4_800, 480, 2_880, fresh = true, routed = false))
        assertTrue(fence.reached(2, 4_800, 480, 2_880, fresh = true, routed = true))
        assertNull(turn.takeFence())
    }

    @Test fun dialogueContinuesOnCourtesyQuestionsIncompleteSpeechAndInterruption() {
        val turn = CallFarewellPlayback()
        for ((caller, complete, reply) in listOf(
            Triple("Thanks", true, "You're welcome, do you have any other questions?"),
            Triple("Okay", true, "Thank you."),
            Triple("I'll think about it", true, "That works."),
            Triple("Goodbye", false, "Okay, goodbye"),
            Triple("I have another question", true, "Did you just say 'that's all for now'?"),
            Triple("How do I end a sales call", true, "For a sales call you can say: thank you, we can leave it there."),
            Triple("Give me an example", true, "For example, thank you, that's all for now."),
            Triple("What did he say just now", true, "The other party said, thank you, that's all for now."),
        )) {
            turn.afterPairedFlush()
            turn.callerFinal(caller, complete)
            turn.audioStarted()
            turn.audio(480)
            turn.audioEnded()
            turn.assistantFinal(reply)
            assertNull(turn.takeFence())
        }
        turn.callerFinal("Okay, goodbye", complete = true)
        turn.assistantFinal("Okay, goodbye")
        turn.audioStarted()
        turn.audio(480)
        turn.cancelCandidate()
        turn.audioEnded()
        assertNull(turn.takeFence())
    }

    @Test fun explicitFarewellWorksWhenAudioEndsBeforeText() {
        val turn = CallFarewellPlayback()
        turn.callerFinal("Okay, goodbye", complete = true)
        turn.audioStarted()
        turn.audio(480)
        turn.audioEnded()
        assertNull(turn.takeFence())
        turn.assistantFinal("Okay, goodbye")
        val fence = turn.takeFence()
        assertNotNull(fence)
        assertTrue(checkNotNull(fence).explicit)
    }
}
