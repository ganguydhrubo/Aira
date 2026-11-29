package com.ganguydhrubo.aira.settings.ui.models

import com.ganguydhrubo.aira.i18n.ResFileTexts
import com.ganguydhrubo.aira.i18n.UiText
import com.ganguydhrubo.aira.i18n.UiTexts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** The copy in the key pool that depends on the number of keys: asserted against the real English text, with the count going into the plural entry. */
class KeyPoolCopyTest {
    private var previous: UiTexts? = null

    @Before fun rememberTexts() { previous = UiText.source }
    @After fun restoreTexts() { UiText.source = previous }

    @Test fun sectionTitleFollowsTheNumberOfKeys() {
        UiText.source = ResFileTexts.english
        assertEquals("API Keys", KeyPoolCopy.sectionTitle(0))
        assertEquals("API Key Pool · 1 key", KeyPoolCopy.sectionTitle(1))
        assertEquals("API Key Pool · 3 keys · auto-rotating", KeyPoolCopy.sectionTitle(3))
    }

    @Test fun footerNoteOnlyOnceAKeyExists() {
        UiText.source = ResFileTexts.english
        assertNull(KeyPoolCopy.footerNote(0))
        assertEquals("Add more keys to enable automatic failover rotation.", KeyPoolCopy.footerNote(1))
        assertEquals("Keys rotate automatically. Any key that hits a 429 rate-limit or timeout is skipped until it recovers — zero downtime.",
            KeyPoolCopy.footerNote(2))
    }

    @Test fun pastedKeyCountsAreSaidWhereverKeysArePasted() {
        UiText.source = ResFileTexts.english
        assertEquals("2 keys detected — all will be added to the rotation pool", KeyPoolCopy.detectedAdd(2))
        assertEquals("✓ Key Pool: 3 API keys detected (auto-rotating on 429/timeout)", KeyPoolCopy.detectedChange(3))
        assertEquals("2 keys detected — pool will auto-rotate on rate-limit or timeout", KeyPoolCopy.detectedSetup(2))
    }

    @Test fun addConfirmNamesTheCountOnlyForSeveralKeys() {
        UiText.source = ResFileTexts.english
        assertEquals("Save", KeyPoolCopy.addConfirm(1, "Save"))
        assertEquals("Add 3 Keys", KeyPoolCopy.addConfirm(3, "Save"))
    }

    @Test fun providerLineNamesThePoolOnlyForSeveralKeys() {
        UiText.source = ResFileTexts.english
        assertEquals("deepseek-chat", KeyPoolCopy.providerLine("deepseek-chat", 1))
        assertEquals("deepseek-chat · Key Pool (2 keys)", KeyPoolCopy.providerLine("deepseek-chat", 2))
    }

    @Test fun providersSubtitleCountsProvidersWithThePluralForms() {
        UiText.source = ResFileTexts.english
        assertEquals("No providers connected", KeyPoolCopy.providersSubtitle(0, 0))
        // Only one provider but several keys in the pool: the provider count uses the singular, no longer written as "1 providers"
        assertEquals("1 provider · 3 keys in pool", KeyPoolCopy.providersSubtitle(1, 3))
        assertEquals("2 providers · 5 keys in pool", KeyPoolCopy.providersSubtitle(2, 5))
        assertEquals("2 providers", KeyPoolCopy.providersSubtitle(2, 1))
    }
}
