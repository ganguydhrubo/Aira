package com.ganguydhrubo.aira.core.learn.replay

import com.ganguydhrubo.aira.core.tool.ToolIndex
import com.ganguydhrubo.aira.core.tool.ToolInfo
import com.ganguydhrubo.aira.core.tool.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteShareTest {
    private val tap = RouteStep("phone_tap", """{"ref":"@e1","snapshotId":"snap1"}""",
        Selector("button", "Check in", "ex:id/sign", listOf(10, 20, 30, 40), 0, uniqueAtRecord = true),
        Anchors("com.example.rewards", listOf("Me")), Anchors("com.example.rewards", listOf("Checked in")))
    private val type = RouteStep("phone_type_text", """{"text":"{1}"}""",
        Selector("edittext", "", "ex:id/search", listOf(0, 0, 900, 60), 0),
        Anchors("com.example.rewards", listOf("Home")), Anchors("com.example.rewards", listOf("Home")))

    private fun route(vararg steps: RouteStep) = Route(
        id = "r1", template = "Check in on Example Rewards", slots = 0, packages = listOf("com.example.rewards"),
        appVersions = mapOf("com.example.rewards" to "12.0"), steps = steps.toList(), lastUsedMs = 0L,
    )

    private val tools = ToolIndex(listOf(
        info("phone_tap", Verb.Tap, routable = true),
        info("phone_type_text", Verb.TypeText, routable = true),
        info("phone_run", Verb.PhoneRun, routable = false),
    ))

    private fun info(name: String, verb: Verb, routable: Boolean) = object : ToolInfo {
        override val name = name
        override val verb = verb
        override val capability = "phone"
        override val batchable = false
        override val routable = routable
        override val label = null
    }

    /** The fingerprint judges "the same route" the same way as [samePath]: anchors do not count; tool, arguments and target do. */
    @Test fun fingerprintIgnoresAnchorsAndAgreesWithSamePath() {
        val a = route(tap)
        val otherAnchors = a.copy(steps = listOf(
            tap.copy(before = Anchors("com.example.rewards", listOf("Home")), after = Anchors("com.example.rewards", listOf("Done")))))
        assertEquals(RouteFingerprint.of(a), RouteFingerprint.of(otherAnchors))
        assertTrue(samePath(a, otherAnchors))
        // If any of the template, arguments, target or app differs, the fingerprints differ
        assertNotEquals(RouteFingerprint.of(a), RouteFingerprint.of(a.copy(template = "Rewards check-in")))
        assertNotEquals(RouteFingerprint.of(a), RouteFingerprint.of(a.copy(steps = listOf(tap.copy(argsJson = "{}")))))
        assertNotEquals(RouteFingerprint.of(a), RouteFingerprint.of(a.copy(steps = listOf(
            tap.copy(target = tap.target!!.copy(ordinal = 1))))))
        assertNotEquals(RouteFingerprint.of(a), RouteFingerprint.of(a.copy(packages = listOf("com.example.other"))))
        // The order of package names does not affect the fingerprint
        assertEquals(RouteFingerprint.of(a.copy(packages = listOf("a", "b"))), RouteFingerprint.of(a.copy(packages = listOf("b", "a"))))
    }

    @Test fun roundtripKeepsContentAndPassesLint() {
        val share = RouteShare.of(route(tap, type), "Rewards check-in", "Open the app and tap Check in")
        val back = RouteShare.decode(share.encode())
        assertEquals(share, back)
        assertEquals(share.fingerprint, RouteFingerprint.of(back.route))
        assertEquals(emptyList<String>(), RouteShareLint.check(back, tools))
    }

    @Test fun lintRejectsUnknownNonRoutableAndTamperedContent() {
        val unknown = RouteShare.of(route(tap.copy(tool = "no_such_tool")), "x")
        assertEquals(listOf("step 1: unknown tool no_such_tool"), RouteShareLint.check(unknown, tools))
        val notRoutable = RouteShare.of(route(tap.copy(tool = "phone_run")), "x")
        assertEquals(listOf("step 1: phone_run is not a replayable action"), RouteShareLint.check(notRoutable, tools))
        // The content was changed but the fingerprint was not recomputed: rejected
        val tampered = RouteShare.decode(RouteShare.of(route(tap), "x").encode().replace("Check in", "Done"))
        assertTrue(RouteShareLint.check(tampered, tools).any { it.startsWith("fingerprint") })
        // Disabled, empty template, arguments that are not a JSON object
        val disabled = RouteShare.of(route(tap).copy(disabled = true), "x")
        assertTrue(RouteShareLint.check(disabled, tools).any { it.contains("disabled") })
        val blank = RouteShare.of(route(tap).copy(template = " "), "x")
        assertTrue(RouteShareLint.check(blank, tools).any { it.contains("template") })
        val badArgs = RouteShare.of(route(tap.copy(argsJson = "not json")), "x")
        assertTrue(RouteShareLint.check(badArgs, tools).any { it.contains("not a JSON object") })
    }

    /** The apps a route actually touches come from the anchors; the review uses them to check that "no step goes outside the declared apps". */
    @Test fun touchedPackagesComesFromAnchors() {
        val share = RouteShare.of(route(tap, type), "Rewards check-in")
        assertEquals(setOf("com.example.rewards"), RouteShareLint.touchedPackages(share))
        val extra = share.copy(route = share.route.copy(steps = listOf(
            tap, type.copy(before = Anchors("com.other", listOf("Home"))))))
        assertEquals(setOf("com.example.rewards", "com.other"), RouteShareLint.touchedPackages(extra))
        // The last step jumps into another app after the tap (e.g. tapping share): before this step it is in the original app, after it in another app, and there are no steps after it, but the other app counts as touched too
        val jumps = share.copy(route = share.route.copy(steps = listOf(
            type, tap.copy(target = tap.target!!.copy(name = "Share"), after = Anchors("com.other", listOf("Share to"))))))
        assertEquals(setOf("com.example.rewards", "com.other"), RouteShareLint.touchedPackages(jumps))
    }

    @Test fun lintRejectsOversizedShares() {
        val big = RouteShare.of(route(tap.copy(argsJson = """{"pad":"${"x".repeat(MAX_ROUTE_BYTES)}"}""")), "x")
        val problems = RouteShareLint.check(big, tools)
        assertTrue(problems.any { it.contains("exceeds") })
    }

    @Test fun unknownSchemaIsRejected() {
        val current = RouteShare.of(route(tap), "x")
        assertEquals(current, RouteShare.decode(current.encode()))
        try {
            RouteShare.decode(current.encode().replace("\"schema\":1", "\"schema\":99"))
            org.junit.Assert.fail("unknown schema must be rejected")
        } catch (e: IllegalArgumentException) {
            // A version it does not recognise is not accepted
        }
    }
}
