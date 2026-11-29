package com.ganguydhrubo.aira.voice.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** When too many words are held to talk: whole finished sentences at the front are dropped, and the newest words stay visible. Here "does it fit" is measured by character count, while the UI measures the number of lines by real layout. */
class VoiceCopyFitTest {
    private fun fits(max: Int): (String, String) -> Boolean = { s, t -> (s + t).length <= max }

    @Test fun shortTextIsUntouched() {
        assertEquals("ЗΫ." to "ήί", VoiceCopy.fitHeard("ЗΫ.", "ήί", fits(20)))
        assertEquals("" to "", VoiceCopy.fitHeard("", "", fits(0)))
    }

    @Test fun finishedSentencesAreDroppedFromTheFrontOneByOne() {
        val stable = "ΨЖԽԾ.ΨΩԽԾ!ΨδԽԾ?"
        // The last two sentences and the one still being spoken fit
        assertEquals("…ΨΩԽԾ!ΨδԽԾ?" to "ΨԿ", VoiceCopy.fitHeard(stable, "ΨԿ", fits(13)))
        // Only the last sentence fits
        assertEquals("…ΨδԽԾ?" to "ΨԿ", VoiceCopy.fitHeard(stable, "ΨԿ", fits(9)))
        // None of the finished ones fit: only the one still being spoken is kept
        assertEquals("…" to "ΨԿԽԾ", VoiceCopy.fitHeard(stable, "ΨԿԽԾ", fits(6)))
    }

    // The sentence still being spoken is itself very long: keep its end
    @Test fun aLongCurrentSentenceKeepsItsEnd() {
        assertEquals("…" to "ՀՁՂՃ", VoiceCopy.fitHeard("ΗՄԷ.", "ЖΩδԿՀՁՂՃ", fits(5)))
        assertEquals("…" to "", VoiceCopy.fitHeard("ΗՄԷ.", "ЖΩδ", fits(1)))
    }

    // With no sentence end to break at (a whole stretch not cut into sentences yet) keep the end directly
    @Test fun noSentenceBreakFallsBackToTheEnd() {
        assertEquals("…" to "щъ", VoiceCopy.fitHeard("цчш,", "щъ", fits(3)))
    }

    @Test fun latinSentencesBreakAfterPeriods() {
        assertEquals("…Second one." to " third", VoiceCopy.fitHeard("First one. Second one.", " third", fits(20)))
    }
}
