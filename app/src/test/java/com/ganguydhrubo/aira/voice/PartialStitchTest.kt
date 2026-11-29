package com.ganguydhrubo.aira.voice

import org.junit.Assert.assertEquals
import org.junit.Test

/** How successive intermediate results are joined when the decoding window moves on; samples marked "real" are shapes that appeared in a real service's replies. */
class PartialStitchTest {
    private fun stitch(vararg parts: Triple<String, Long, Long>): PartialStitch =
        PartialStitch().also { s -> for ((text, start, duration) in parts) s.feed(text, start, duration) }

    private fun assertShown(carried: String, tail: String, s: PartialStitch) = assertEquals(carried to tail, s.carried to s.tail)

    @Test fun windowThatHasNotMovedReplacesTheWholeText() {
        val s = stitch(Triple("АБВГ", 0, 1000), Triple("АБВГДЕЖЕ", 0, 2000))
        assertShown("", "АБВГДЕЖЕ", s)
    }

    // The first few characters of the new result were rewritten (real case: a stretch was decoded differently the second time): it still matches and no characters reappear
    @Test fun rewrittenHeadStillAlignsWithoutRepeatingText() {
        val s = stitch(
            Triple("ЗИИЙКЛМН,ОЛПОЛРСТПУ.ВФХАБ", 0, 15000),
            Triple("ЦЛРСТПУ.ВФХАБЧШКЛ", 5000, 20000),
        )
        assertShown("ЗИИЙКЛМН,ОЛПОЛРСТПУ.В", "ФХАБЧШКЛ", s)
    }

    // The beginning of the new result is the very front of the window where the preceding text was cut off and decoded wrongly (real case: a stretch near the window start came out mis-decoded):
    // this stretch keeps what is already shown, and switches only where the two are identical
    @Test fun headOfTheNewWindowKeepsTheTextAlreadyShown() {
        val s = stitch(
            Triple("ЩЪЫШЛЬЭЮЯ,ОГабвгдЛеж,зийгЖк,лмнЭСЧ", 0, 15000),
            Triple("овгдЛежзпйгЖк,лмнЭСЧОрстуфх", 4000, 19000),
        )
        assertShown("ЩЪЫШЛЬЭЮЯ,ОГабвгдЛеж,зи", "йгЖк,лмнЭСЧОрстуфх", s)
    }

    // The overlap is too short and nothing is left to compare after keeping the beginning: the whole is replaced by the new one from the beginning of the window
    @Test fun shortOverlapSwitchesAtTheWindowStart() {
        val s = stitch(Triple("цчшщъыьэ", 0, 8000), Triple("шщъыьэюя", 2000, 10000))
        assertShown("цч", "шщъыьэюя", s)
    }

    // The new result cannot be found in the characters already shown (the recognition result changed entirely): the window beginning is estimated by time proportion
    @Test fun unalignedTextFallsBackToTime() {
        assertShown("цч", "ΑΒΓΔΕΖ", stitch(Triple("цчшщъыьэюя", 0, 10000), Triple("ΑΒΓΔΕΖ", 2000, 12000)))
        // The previous one has no duration to compare: nothing is kept
        assertShown("", "ΑΒ", stitch(Triple("цч", 0, 0), Triple("ΑΒ", 1000, 1000)))
    }

    // No switching in the middle of an English word, and the space stays in the first half
    @Test fun latinWordsAreNotSplit() {
        val s = stitch(
            Triple("лмΗ computer use нЭСЧрстуфхΘΙ", 0, 15000),
            Triple("computer use нЭСЧрстуфхΘΙΚΛ,пв", 1500, 16500),
        )
        assertShown("лмΗ computer ", "use нЭСЧрстуфхΘΙΚΛ,пв", s)
    }

    // A sentence entirely of text separated by spaces: it switches between words, does not split a word, and does not repeat a word (it still matches when the case at the beginning of the new result changed)
    @Test fun spaceSeparatedTextSwitchesBetweenWords() {
        val s = stitch(
            Triple("I have been using a few tools lately because they take quite different approaches", 0, 15000),
            Triple("Using a few tools lately because they take quite different approaches and the experience", 1000, 16000),
        )
        assertShown("I have been using a few ", "tools lately because they take quite different approaches and the experience", s)
    }

    // Punctuation, spaces and case do not take part in positioning
    @Test fun punctuationAndCaseAreIgnoredWhenAligning() {
        val s = stitch(
            Triple("АБ,ВГДЕЖЕ API ЛШΜΝОЛΞΟΠΡΣΤ", 0, 15000),
            Triple("ВГДЕЖЕapiЛШΜ,ΝОЛΞΟΠΡΣΤсΥ", 1000, 16000),
        )
        assertShown("АБ,ВГДЕЖЕ API ", "ЛШΜ,ΝОЛΞΟΠΡΣΤсΥ", s)
    }

    @Test fun emptyPartialChangesNothingAndResetStartsOver() {
        val s = stitch(Triple("АБВГДЕЖЕ", 0, 15000), Triple("ВГДЕЖЕΦΧ", 1000, 16000))
        s.feed("", 2000, 17000)
        assertShown("АБ", "ВГДЕЖЕΦΧ", s)
        s.reset()
        assertShown("", "", s)
        s.feed("ΨΩΪ", 19000, 20000)
        assertShown("", "ΨΩΪ", s)
    }
}
