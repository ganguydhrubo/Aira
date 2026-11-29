package com.ganguydhrubo.aira.core.learn.teach

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeachRouteTest {
    private val launcher = "com.android.launcher3"

    private fun step(
        id: Int,
        pkg: String?,
        kind: TeachKind,
        node: String? = null,
        title: String? = null,
    ) = TeachStep(
        id = id,
        atMs = id * 1_000L,
        packageName = pkg,
        window = title,
        kind = kind,
        nodeName = node,
        viewId = null,
        insufficient = false,
        sensitiveOmitted = false,
        needsClarification = false,
    )

    private fun fold(
        steps: List<TeachStep>,
        launchers: Set<String> = setOf(launcher),
        browsers: Set<String> = emptySet(),
    ) = TeachRoute.fold(steps, launchers, browsers) { it }

    @Test fun foldsLauncherStepsIntoOneDirectLaunch() {
        val steps = listOf(
            step(0, launcher, TeachKind.Window, title = "Home screen"),
            step(1, launcher, TeachKind.Click, node = "Example Feed"),
            step(2, "com.example.feed", TeachKind.Window, title = "Home"),
            step(3, "com.example.feed", TeachKind.Click, node = "Search"),
        )
        val route = fold(steps)
        assertEquals(2, route.steps.size)
        assertTrue(route.steps[0].text.startsWith("Launch"))
        assertTrue(route.steps[1].text.contains("Clicked \"Search\""))
        assertEquals(2, route.folded.size)
        assertTrue(route.folded.any { it.contains("Example Feed") })
        assertEquals(listOf("com.example.feed"), route.apps.map { it.packageName })
        assertFalse(route.apps.single().browser)
    }

    @Test fun appSwitchMidDemoBecomesOneSwitchStep() {
        val steps = listOf(
            step(0, "com.a", TeachKind.Click, node = "Home"),
            step(1, launcher, TeachKind.Window, title = "Home screen"),
            step(2, launcher, TeachKind.Click, node = "App B"),
            step(3, "com.b", TeachKind.Window, title = "Home"),
            step(4, "com.b", TeachKind.Click, node = "Start"),
            step(5, launcher, TeachKind.Window, title = "Home screen"),
            step(6, launcher, TeachKind.Click, node = "App A"),
            step(7, "com.a", TeachKind.Click, node = "Back"),
        )
        val route = TeachRoute.fold(steps, setOf(launcher), emptySet()) { if (it == "com.a") "A" else "B" }
        assertEquals(listOf("com.a", "com.b"), route.apps.map { it.packageName })
        assertEquals(5, route.steps.size)
        assertTrue(route.steps[0].text.contains("Clicked \"Home\""))
        assertEquals("Switch to B", route.steps[1].text)
        assertTrue(route.steps[2].text.contains("Clicked \"Start\""))
        assertEquals("Return to A", route.steps[3].text)
        assertTrue(route.steps[4].text.contains("Clicked \"Back\""))
        assertEquals(4, route.folded.size)
    }

    @Test fun unknownLauncherLeavesEveryStepUntouched() {
        val steps = listOf(
            step(0, launcher, TeachKind.Window, title = "Home screen"),
            step(1, launcher, TeachKind.Click, node = "Example Feed"),
            step(2, "com.example.feed", TeachKind.Window, title = "Home"),
        )
        val route = fold(steps, launchers = emptySet())
        assertEquals(3, route.steps.size)
        assertEquals(steps.map { teachLine(it) }, route.steps.map { it.text })
        assertTrue(route.folded.isEmpty())
    }

    @Test fun demoStartedInsideAnAppDoesNotInventALaunchStep() {
        val steps = listOf(
            step(0, "com.example.feed", TeachKind.Window, title = "Home"),
            step(1, "com.example.feed", TeachKind.Click, node = "Search"),
        )
        val route = fold(steps)
        assertEquals(1, route.steps.size)
        assertTrue(route.steps.none { it.kind == null })
        assertTrue(route.steps.single().text.contains("Clicked \"Search\""))
        assertTrue(route.folded.isEmpty())
    }

    @Test fun windowOnlyPackagesDoNotBecomeTheEntryApp() {
        val steps = listOf(
            step(0, launcher, TeachKind.Window, title = "Home screen"),
            step(1, launcher, TeachKind.Click, node = "Example Feed"),
            step(2, "com.example.board", TeachKind.Window, title = "Leftmost screen"),
            step(3, "com.example.feed", TeachKind.Window, title = "Home"),
            step(4, "com.example.feed", TeachKind.Click, node = "Search"),
        )
        val route = fold(steps)
        assertEquals(listOf("com.example.feed"), route.apps.map { it.packageName })
        assertEquals(2, route.steps.size)
        assertTrue(route.steps[0].text.startsWith("Launch"))
        assertTrue(route.steps[1].text.contains("Clicked \"Search\""))
    }

    @Test fun marksTheDefaultBrowserForThePrompt() {
        val steps = listOf(step(0, "com.browser", TeachKind.Click, node = "Search"))
        val route = fold(steps, browsers = setOf("com.browser"))
        assertTrue(route.apps.single().browser)
    }

    /** A demonstration with only windows and no taps (the browser gave no clicks at all) folds to no real action, and must not invent an app entrance out of nothing. */
    @Test fun aWindowOnlyDemoFoldsToNoRealAction() {
        val steps = listOf(
            step(0, launcher, TeachKind.Window, title = "Home screen"),
            step(1, "com.android.edge", TeachKind.Window, title = "New tab page"),
            step(2, "com.android.edge", TeachKind.Window, title = "Search results"),
        )
        val route = fold(steps)
        assertTrue(route.steps.none { it.kind != null })
        assertTrue(route.apps.isEmpty())
        assertTrue(route.folded.isNotEmpty())
    }
}
