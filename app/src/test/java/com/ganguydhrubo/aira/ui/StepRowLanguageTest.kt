package com.ganguydhrubo.aira.ui

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.UiText
import com.ganguydhrubo.aira.i18n.UiTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import com.ganguydhrubo.aira.chat.ui.StepRow
import com.ganguydhrubo.aira.chat.ui.StepState

class StepRowLanguageTest {

    @Before
    fun setUp() {
        // The unit test has no App process to install UiText.source; pin ui_locale to an English value so the texts are stable.
        UiText.source = object : UiTexts {
            override fun string(id: Int, args: Array<out Any?>): String =
                if (id == R.string.ui_locale) "en" else ""

            override fun plural(id: Int, count: Int, args: Array<out Any?>): String = ""
        }
    }

    @Test
    fun testShouldHideHanOnlyReason() {
        assertTrue(StepRow.shouldHideRawReason("\u9023\u7D61\u5148\u78BA\u8A8D Ved"))
        assertTrue(StepRow.shouldHideRawReason("\u8A2D\u5B9A\u78BA\u8A8D\u201Cved\u201D"))
    }

    @Test
    fun testShouldKeepEnglishReason() {
        assertFalse(StepRow.shouldHideRawReason("Tap search button to find Ved"))
        assertFalse(StepRow.shouldHideRawReason("Type \"ved\" in search box"))
        assertFalse(StepRow.shouldHideRawReason(""))
    }

    @Test
    fun testShouldKeepJapaneseReason() {
        // Under a Japanese UI, a Japanese reason written by the model per the language directive: it has kanji and also kana, so it is not Han-only and must not be hidden.
        assertFalse(StepRow.shouldHideRawReason("\u691C\u7D22\u30DC\u30BF\u30F3\u3092\u30BF\u30C3\u30D7\u3057\u3066\u9023\u7D61\u5148\u3092\u63A2\u3059"))
        assertFalse(StepRow.shouldHideRawReason("\u300C\u30E1\u30E2\u300D\u30A2\u30D7\u30EA\u3092\u958B\u304F"))
    }

    @Test
    fun testShouldHideKanjiOnlyReason() {
        // Text of kanji only with no kana cannot be told apart from other Han-only text, so it still falls back (a known limitation, asserted honestly).
        assertTrue(StepRow.shouldHideRawReason("\u8A2D\u5B9A\u78BA\u8A8D"))
    }

    @Test
    fun testStepRowTextFallback() {
        // When the UI language is English (ui_locale=en installed above), a reason in Han script output by the model falls back to the localized title.
        val rowFallback = StepRow(
            step = 1,
            title = "Tap · Notes",
            subtitle = "",
            state = StepState.Ok,
            reason = "\u8A2D\u5B9A\u78BA\u8A8D",
        )
        assertEquals("Tap · Notes", rowFallback.text)

        // When the model outputs an English reason, it is always shown directly.
        val rowEnglish = StepRow(
            step = 1,
            title = "Tap · Notes",
            subtitle = "",
            state = StepState.Ok,
            reason = "Tap \"Notes\" icon to open app",
        )
        assertEquals("Tap \"Notes\" icon to open app", rowEnglish.text)
    }

    @Test
    fun testStepRowTextShowsJapaneseReasonUnderJapaneseUi() {
        // Japanese UI (ui_locale=ja): a Japanese reason (with kanji) written by the model per the language directive is shown directly and does not fall back to the localized title.
        UiText.source = object : UiTexts {
            override fun string(id: Int, args: Array<out Any?>): String =
                if (id == R.string.ui_locale) "ja" else ""

            override fun plural(id: Int, count: Int, args: Array<out Any?>): String = ""
        }
        val row = StepRow(
            step = 1,
            title = "タップ · Notes",
            subtitle = "",
            state = StepState.Ok,
            reason = "\u300C\u30E1\u30E2\u300D\u30A2\u30D7\u30EA\u3092\u958B\u304F",
        )
        assertEquals("\u300C\u30E1\u30E2\u300D\u30A2\u30D7\u30EA\u3092\u958B\u304F", row.text)
    }
}
