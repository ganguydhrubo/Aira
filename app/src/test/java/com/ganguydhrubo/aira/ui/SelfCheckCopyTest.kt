package com.ganguydhrubo.aira.ui

import com.ganguydhrubo.aira.about.Diagnostics
import com.ganguydhrubo.aira.core.selfcheck.Advice
import com.ganguydhrubo.aira.core.selfcheck.CheckResult
import com.ganguydhrubo.aira.core.selfcheck.CheckStatus
import com.ganguydhrubo.aira.core.selfcheck.DeviceFacts
import com.ganguydhrubo.aira.core.selfcheck.SelfCheck
import com.ganguydhrubo.aira.core.selfcheck.SelfCheckReport
import com.ganguydhrubo.aira.core.selfcheck.SelfCheckState
import com.ganguydhrubo.aira.i18n.PlainTexts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SelfCheckCopyTest {
    @get:Rule val texts = PlainTexts()

    private val jargon = listOf("shell", "Binder", "uid", "adb", "SDK", "ABI")

    /** The report uses the same redaction as "Copy diagnostics": IPs, ports, emails and credential-like values never appear. */
    @Test
    fun reportIsSanitizedLikeDiagnostics() {
        val facts = DeviceFacts("Acme", "Phone 7", "14", 34, listOf("arm64-v8a"), 8L shl 30, 1080, 2400, true, "0.1.21", "abc1234")
        val state = SelfCheckState(
            SelfCheckState.Phase.Done,
            SelfCheck.entries.map { CheckResult(it, CheckStatus.Pass, "ok") }.toMutableList().also {
                it[SelfCheck.HELPER.ordinal] = CheckResult(SelfCheck.HELPER, CheckStatus.Fail, "connect 192.168.1.20:37011 failed, token=abcdef123456 me@example.com", Advice.Error)
            },
            facts, 30_000,
        )
        val text = SelfCheckReport.render(state, Diagnostics::sanitize)
        assertFalse(text.contains("192.168"))
        assertFalse(text.contains("me@example.com"))
        assertFalse(text.contains("abcdef123456"))
        assertTrue(text.contains("3 helper: FAIL — connect <ip> failed"))
    }
}
