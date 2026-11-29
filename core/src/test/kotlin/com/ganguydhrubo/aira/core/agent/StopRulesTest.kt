package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.safety.guard.GuardVerdict
import com.ganguydhrubo.aira.core.safety.guard.Severity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-of-task wording when injection does not work on custom-drawn / anti-automation UIs (some chat apps, the GitHub client and the like): it must tell the user "the app does not respond to automation",
 * and not just state the symptom "controls cannot be read".
 */
class StopRulesTest {
    @Test fun treeBlindNoProgressSaysAppUnresponsive() {
        val v = GuardVerdict("no_progress", Severity.Stop, buildJsonObject { put("treeBlind", true) })
        assertTrue(StopRules.guard(v).reason.contains("not respond"))
    }

    @Test fun plainNoProgressKeepsGenericMessage() {
        val v = GuardVerdict("no_progress", Severity.Stop, buildJsonObject { put("unchanged", 3) })
        assertTrue(StopRules.guard(v).reason.contains("did not change"))
    }
}
