package com.ganguydhrubo.aira.calls

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallFarewellPolicyTest {
    @Test fun recognizesCompleteDirectClosingsInNaturalSpeech() {
        listOf(
            "Goodbye.", "Bye!", "Bye bye", "ok thanks bye", "Thank you, goodbye!", "Goodbye, thanks!",
            "Okay, that's all for now, bye.", "I have nothing else, talk to you later, bye.",
            "I'll hang up now", "I will just hang up.", "You can hang up!", "Please hang up.",
            "Go ahead and hang up the phone.", "Please end the call.", "You can end the call now.",
        ).forEach { assertTrue(it, CallFarewellPolicy.isExplicitCallerFarewell(it)) }
    }

    @Test fun ordinaryAcknowledgementsAndOpenEndedClosuresAreNotHangupConsent() {
        listOf("", ".", "ok", "Okay, thanks.", "No problem", "I have nothing else.", "That's all for now.",
            "Talk later", "b", "Hung up", "Alright, much appreciated", "Call ended").forEach {
            assertFalse(it, CallFarewellPolicy.isExplicitCallerFarewell(it))
        }
    }

    @Test fun questionsNegationsAndQuotesDoNotTriggerHangup() {
        listOf(
            "Did I say goodbye?", "Can I hang up now", "Can you hang up?", "Hang up now?", "Is it okay to end the call?",
            "Don't hang up.", "Don't hang up yet.", "I haven't said goodbye", "Don't tell me to hang up",
            "‘goodbye’", "He said goodbye", "I told him to hang up", "He said: ‘you can hang up’", "Please write down the word goodbye",
            "Can I hang up first and call back? Goodbye", "It's fine, no need to hang up, goodbye",
        ).forEach { assertFalse(it, CallFarewellPolicy.isExplicitCallerFarewell(it)) }
    }

    @Test fun aFarewellWithMoreBusinessStillLeavesTheCallOpen() {
        listOf(
            "Goodbye, wait I have one more question", "I'll hang up, but let me confirm once more", "Ok, change it to three, goodbye",
            "Bye, and by the way ask me the time", "Saying goodbye earlier was a joke", "Let's end it there, goodbye. Don't hang up!",
            "bye ".repeat(30),
        ).forEach { assertFalse(it, CallFarewellPolicy.isExplicitCallerFarewell(it)) }
    }
}
