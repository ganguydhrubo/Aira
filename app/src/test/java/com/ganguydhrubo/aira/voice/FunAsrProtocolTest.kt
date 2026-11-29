package com.ganguydhrubo.aira.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Messages of a self-hosted Fun-ASR real-time service; the samples are modelled on a real service's replies (non-Latin text, one sentence). */
class FunAsrProtocolTest {
    @Test fun openingAndClosingAreThePlainTextCommands() {
        val p = FunAsrProtocol()
        assertEquals(listOf("START"), p.opening())
        assertEquals(listOf("STOP"), p.closing())
        assertEquals(0L, p.packetGapMs)
    }

    // When a language is set, LANGUAGE (the language name used in the server prompt) is sent before START; on automatic it is not sent
    @Test fun languageIsSentBeforeStart() {
        assertEquals(listOf("LANGUAGE:Japanese", "START"), FunAsrProtocol(AsrLanguage.Japanese).opening())
        assertEquals(listOf("LANGUAGE:English", "START"), FunAsrProtocol(AsrLanguage.English).opening())
        assertEquals(listOf("LANGUAGE:Korean", "START"), FunAsrProtocol(AsrLanguage.Korean).opening())
        assertEquals(listOf("START"), FunAsrProtocol(AsrLanguage.Auto).opening())
        // The server confirms LANGUAGE before "started"; that confirmation does not count as the start
        assertEquals(LiveAsrUpdate.None, FunAsrProtocol(AsrLanguage.English).read("""{"event": "language_set", "language": "English"}"""))
    }

    @Test fun snapshotsReplaceTheWholeTextAndFinalWaitsForStopped() {
        val p = FunAsrProtocol()
        assertEquals(LiveAsrUpdate.Started, p.read("""{"event": "started"}"""))
        assertEquals(LiveAsrUpdate.Text("", ""), p.read("""{"sentences": [], "partial": "", "partial_start_ms": 0, "duration_ms": 500, "is_final": false}"""))
        assertEquals(LiveAsrUpdate.Text("", "ЗΫ,ά."), p.read("""{"sentences": [], "partial": "ЗΫ,ά.", "partial_start_ms": 0, "duration_ms": 1000, "is_final": false}"""))
        assertEquals(
            LiveAsrUpdate.Text("έήίΰα.", "βγδεζη"),
            p.read("""{"sentences": [{"text": "έήίΰα.", "start": 0, "end": 1800, "spk": 0}], "partial": "βγδεζη", "partial_start_ms": 1800, "duration_ms": 3000, "is_final": false}"""),
        )
        val final = """{"sentences": [{"text": "έήίΰα.", "start": 0, "end": 1800}, {"text": "βγδεЖθζη.", "start": 1800, "end": 6867}], "partial": "", "partial_start_ms": 0, "duration_ms": 6867, "is_final": true}"""
        assertEquals(LiveAsrUpdate.Text("έήίΰα.βγδεЖθζη.", ""), p.read(final))
        assertEquals(LiveAsrUpdate.Ended("έήίΰα.βγδεЖθζη."), p.read("""{"event": "stopped"}"""))
    }

    // When one utterance is long and not yet cut into sentences the server decodes only the latest 15 seconds: words that fall out as the window moves are kept in the preview and not deleted; for how they are joined see PartialStitchTest
    @Test fun textThatSlidesOutOfThePartialWindowIsKept() {
        val p = FunAsrProtocol()
        fun partial(text: String, start: Long, duration: Long) =
            p.read("""{"sentences": [], "partial": "$text", "partial_start_ms": $start, "duration_ms": $duration, "is_final": false}""")
        assertEquals(LiveAsrUpdate.Text("", "АБВГДЕЖЕΦΧικЛλμ,νέξοήίπρσΛ."), partial("АБВГДЕЖЕΦΧικЛλμ,νέξοήίπρσΛ.", 0, 15000))
        // The window moved: the new one starts from a later point; the beginning of the overlap keeps what is already shown, and it switches to the new one only where the two are identical
        assertEquals(
            LiveAsrUpdate.Text("АБВГДЕЖЕΦΧ", "ικЛλμ,νέξοήίπρσΛ,τυ"),
            partial("ВГДЕЖЕΦΧικЛλμ,νέξοήίπρσΛ,τυ", 1000, 16000),
        )
        assertEquals(
            LiveAsrUpdate.Text("АБВГДЕЖЕΦΧικЛλμ,", "νέξοήίπρσΛ,τυφК"),
            partial("ЕΦΧικЛλμ.νέξοήίπρσΛ,τυφК", 2000, 17000),
        )
        // The window did not move and the same stretch was decoded again: what is kept stays, and the new one follows it
        assertEquals(
            LiveAsrUpdate.Text("АБВГДЕЖЕΦΧικЛλμ,", "νέξοήίπρσΛ,τυφКχψ"),
            partial("ЕΦΧικЛλμ,νέξοήίπρσΛ,τυφКχψ", 2000, 17500),
        )
        // This stretch is put into sentences as a whole: the kept words are void and only the server's sentences are used; the next stretch starts from scratch and is not aligned with this one
        val whole = "АБВГДЕЖЕΦΧικЛλμ,νέξοήίπρσΛ,τυφКχψ."
        assertEquals(
            LiveAsrUpdate.Text(whole, ""),
            p.read("""{"sentences": [{"text": "$whole", "start": 0, "end": 17800}], "partial": "", "partial_start_ms": 18000, "duration_ms": 18500, "is_final": false}"""),
        )
        assertEquals(
            LiveAsrUpdate.Text(whole, "ΨΩΪ"),
            p.read("""{"sentences": [{"text": "$whole", "start": 0, "end": 17800}], "partial": "ΨΩΪ", "partial_start_ms": 19000, "duration_ms": 20000, "is_final": false}"""),
        )
    }

    // Release while words that fell out are kept: the final result uses only the sentences the server re-decoded as a whole, and does not append the kept stretch
    @Test fun finalIgnoresCarriedText() {
        val p = FunAsrProtocol()
        p.read("""{"sentences": [], "partial": "АБВГДЕЖЕ", "partial_start_ms": 0, "duration_ms": 15000, "is_final": false}""")
        assertEquals(
            LiveAsrUpdate.Text("АБ", "ВГДЕЖЕΦΧ"),
            p.read("""{"sentences": [], "partial": "ВГДЕЖЕΦΧ", "partial_start_ms": 1000, "duration_ms": 16000, "is_final": false}"""),
        )
        assertEquals(
            LiveAsrUpdate.Text("АБВГДЕЖЕΦΧικ.", ""),
            p.read("""{"sentences": [{"text": "АБВГДЕЖЕΦΧικ.", "start": 0, "end": 16500}], "partial": "", "partial_start_ms": 0, "duration_ms": 16500, "is_final": true}"""),
        )
        assertEquals(LiveAsrUpdate.Ended("АБВГДЕЖЕΦΧικ."), p.read("""{"event": "stopped"}"""))
    }

    // The window moved but this one is empty (nobody is speaking at this moment): the kept words are still there, and nothing follows
    @Test fun emptyPartialKeepsCarriedText() {
        val p = FunAsrProtocol()
        p.read("""{"sentences": [], "partial": "АБВГДЕЖЕ", "partial_start_ms": 0, "duration_ms": 15000, "is_final": false}""")
        p.read("""{"sentences": [], "partial": "ВГДЕЖЕΦΧ", "partial_start_ms": 1000, "duration_ms": 16000, "is_final": false}""")
        assertEquals(
            LiveAsrUpdate.Text("АБ", ""),
            p.read("""{"sentences": [], "partial": "", "partial_start_ms": 16500, "duration_ms": 16500, "is_final": false}"""),
        )
    }

    // All the replies of a real service to an utterance of over 40 seconds without a pause (audio recorded on a phone): before the server settles this stretch, every preview with punctuation removed is the beginning of the final result -
    // no words reappear at the seam and no words are mis-decoded at the beginning of the window; after settling, both it and the final result use only the server's sentences
    @Test fun recordedLongUtterancePreviewNeverStraysFromTheFinalText() {
        val lines = FunAsrProtocolTest::class.java.getResource("/voice/funasr-long-utterance.jsonl")!!.readText().trim().lines()
        fun letters(text: String) = text.filter(Char::isLetterOrDigit).lowercase()
        val final = (FunAsrProtocol().read(lines.last()) as LiveAsrUpdate.Text).stable
        val p = FunAsrProtocol()
        var stitched = 0
        for (line in lines.dropLast(1)) {
            val locked = "\"sentences\": []" !in line
            val text = p.read(line) as LiveAsrUpdate.Text
            if (locked) { assertTrue(text.stable, final.startsWith(text.stable.take(20))); continue }
            if (text.stable.isEmpty()) continue
            stitched++
            assertTrue("${text.stable}|${text.tail}", letters(final).startsWith(letters(text.stable + text.tail)))
        }
        assertEquals(18, stitched)
        assertEquals(LiveAsrUpdate.Text(final, ""), p.read(lines.last()))
        assertEquals(LiveAsrUpdate.Ended(final), p.read("""{"event": "stopped"}"""))
    }

    // The "Deployment guide" on the settings page opens this document in the repository: if the document is moved it must be changed together
    @Test fun deployGuidePointsAtADocInThisRepo() {
        val path = FunAsrProtocol.DEPLOY_GUIDE.substringAfter("/blob/main/", "")
        assertTrue(path, path.isNotEmpty() && java.io.File("..", path).isFile)
    }

    // When no audio was sent (or too short) the server gives no final result and replies stopped directly: treated as not understood
    @Test fun stoppedWithoutFinalIsEmpty() {
        assertEquals(LiveAsrUpdate.Ended(""), FunAsrProtocol().read("""{"event": "stopped"}"""))
    }

    @Test fun acknowledgementsDoNotChangeText() {
        val p = FunAsrProtocol()
        assertEquals(LiveAsrUpdate.None, p.read("""{"event": "hotwords_set", "hotwords": ["Aira"]}"""))
        assertEquals(LiveAsrUpdate.None, p.read("""{"event": "language_set", "language": "ԱԲ"}"""))
    }

    @Test fun latinSentencesAreJoinedWithASpace() {
        val p = FunAsrProtocol()
        val update = p.read("""{"sentences": [{"text": "Open Messages"}, {"text": "and send a message"}], "partial": "", "is_final": true}""")
        assertEquals(LiveAsrUpdate.Text("Open Messages and send a message", ""), update)
    }

    @Test fun addressesAreNormalized() {
        assertEquals("ws://192.168.1.10:10095", FunAsrProtocol.normalize("192.168.1.10"))
        assertEquals("ws://192.168.1.10:10095", FunAsrProtocol.normalize(" 192.168.1.10:10095 "))
        assertEquals("ws://asr.lan", FunAsrProtocol.normalize("ws://asr.lan/"))
        assertEquals("ws://asr.lan:8080/asr", FunAsrProtocol.normalize("http://asr.lan:8080/asr/"))
        assertEquals("wss://asr.example.com/ws?room=1", FunAsrProtocol.normalize("https://asr.example.com/ws?room=1"))
        assertEquals("ws://[fd00::5]:10095", FunAsrProtocol.normalize("ws://[fd00::5]:10095"))
        // An address that has been normalised stays unchanged when normalised again
        for (url in listOf("ws://192.168.1.10:10095", "wss://asr.example.com/ws?room=1", "ws://[fd00::5]:10095")) {
            assertEquals(url, FunAsrProtocol.normalize(url))
        }
    }

    @Test fun badAddressesAreRejected() {
        for (bad in listOf("", "  ", "ftp://host", "ws://", "ws://user:pass@host:10095", "two words", "ws://host:port")) {
            assertNull(bad, FunAsrProtocol.normalize(bad))
        }
    }

    @Test fun hostOfDropsPathAndQuery() {
        assertEquals("192.168.1.10:10095", FunAsrProtocol.hostOf("ws://192.168.1.10:10095"))
        assertEquals("asr.example.com", FunAsrProtocol.hostOf("wss://asr.example.com/ws?token=x"))
    }
}
