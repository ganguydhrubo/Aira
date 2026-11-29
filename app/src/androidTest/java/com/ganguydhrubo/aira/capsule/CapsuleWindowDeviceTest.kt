package com.ganguydhrubo.aira.capsule

import android.app.UiAutomation
import android.content.Context
import android.graphics.Bitmap
import android.os.PowerManager
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport.pollUntil
import com.ganguydhrubo.aira.cap.phone.a11y.GestureTapTestActivity
import com.ganguydhrubo.aira.cap.phone.a11y.ScreenAccessibility
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.FeatureFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Two real overlay windows: after collapsing, it is not enough that the accessibility nodes disappear; no half a card may be left on the system canvas either. */
@RunWith(AndroidJUnit4::class)
class CapsuleWindowDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as AiraApp
    private val flags = FeatureFlags.get(app)

    @Test fun closedCardLeavesNoPixelsBehind() {
        val service = DeviceSupport.service()
        val oldMode = flags.capsuleMode()
        val oldQuit = flags.quitRequested()
        val oldHideAtEdge = flags.capsuleHideAtEdge()
        try {
            flags.setQuitRequested(false)
            flags.setCapsuleHideAtEdge(false)
            flags.setCapsuleMode(CapsuleMode.Always)
            instrumentation.runOnMainSync { app.capsule.resume() } // The capsule controller only touches windows on the main thread
            DeviceSupport.startTestActivity(Display.DEFAULT_DISPLAY, GestureTapTestActivity::class.java)
            assertNotNull("test page did not open", pollUntil(5_000) { findText(service, "taps:0") })
            Thread.sleep(300) // Wait for the page enter animation to finish, then record the static baseline used to judge leftover frames
            assertNotNull("idle capsule did not appear", pollUntil(15_000) { find(service, CapsuleCopy.IDLE) })
            Thread.sleep(3_500) // Wait for the capsule entrance animation (about 272ms) to finish and the idle fade-out to run its course (CapsuleFade.IDLE_MS=3s, alpha 1 to 0.4); otherwise the baseline is fully opaque, and when closing the card takes over 3s the capsule has already faded and would be misjudged as a leftover frame
            val baseline = screenshot()

            assertTrue("idle capsule was not clickable", click(service, CapsuleCopy.IDLE))
            assertNotNull("card did not open", pollUntil(5_000) { find(service, CardCopy.COLLAPSE) })
            val opened = pollUntil(5_000) { changedFraction(baseline, screenshot()).takeIf { it > 0.002f } }
            assertNotNull("card did not visibly change the page", opened)

            assertTrue("card close button was not clickable", click(service, CardCopy.COLLAPSE))
            assertNotNull("card accessibility nodes did not close", pollUntil(5_000) {
                true.takeIf { find(service, CardCopy.COLLAPSE) == null }
            })
            val remaining = pollUntil(5_000) { changedFraction(baseline, screenshot()).takeIf { it <= 0.002f } }
            assertNotNull("card pixels remained after closing", remaining)
            Thread.sleep(300)
            assertTrue(
                "card pixels returned after closing",
                changedFraction(baseline, screenshot()) <= 0.002f,
            )
        } finally {
            find(service, CardCopy.COLLAPSE)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            flags.setCapsuleHideAtEdge(oldHideAtEdge)
            flags.setCapsuleMode(oldMode)
            flags.setQuitRequested(oldQuit)
            instrumentation.runOnMainSync { app.capsule.resume() } // The capsule controller only touches windows on the main thread
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }

    /** An expanded card must land on its full geometry: the whole card on screen, horizontally centered, height in place, and not stuck on a half-open scale (#323 point 1). */
    @Test fun openedCardReachesFullCenteredGeometry() {
        val service = DeviceSupport.service()
        val oldMode = flags.capsuleMode()
        val oldQuit = flags.quitRequested()
        val oldHideAtEdge = flags.capsuleHideAtEdge()
        try {
            flags.setQuitRequested(false)
            flags.setCapsuleHideAtEdge(false)
            flags.setCapsuleMode(CapsuleMode.Always)
            instrumentation.runOnMainSync { app.capsule.resume() } // The capsule controller only touches windows on the main thread
            DeviceSupport.startTestActivity(Display.DEFAULT_DISPLAY, GestureTapTestActivity::class.java)
            assertNotNull("test page did not open", pollUntil(5_000) { findText(service, "taps:0") })
            assertNotNull("idle capsule did not appear", pollUntil(15_000) { find(service, CapsuleCopy.IDLE) })
            assertTrue("idle capsule was not clickable", click(service, CapsuleCopy.IDLE))
            assertNotNull("card did not open", pollUntil(5_000) { find(service, CardCopy.COLLAPSE) })

            // Reference = the test page window (filling the usable area of the main screen); card window = the overlay window that contains the collapse button (x)
            val screen = windowBounds(service) { it.text?.toString() == "taps:0" } ?: error("test page window not found")
            val card = pollUntil(5_000) { windowBounds(service) { it.contentDescription?.toString() == CardCopy.COLLAPSE } }
                ?: error("card window not found")
            assertTrue("card extends past the screen: $card vs $screen", card.left >= screen.left - 8 && card.right <= screen.right + 8)
            val drift = abs(card.centerX() - screen.centerX())
            assertTrue("card is not centered: drift ${drift}px of ${screen.width()}px", drift <= screen.width() * 0.06f)
            assertTrue(
                "card is shorter than a fully opened card: ${card.height()}px of ${screen.height()}px",
                card.height() >= screen.height() * 0.45f,
            )
        } finally {
            find(service, CardCopy.COLLAPSE)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            flags.setCapsuleHideAtEdge(oldHideAtEdge)
            flags.setCapsuleMode(oldMode)
            flags.setQuitRequested(oldQuit)
            instrumentation.runOnMainSync { app.capsule.resume() } // The capsule controller only touches windows on the main thread
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }

    /** After "Auto-hide at the edge" is turned on, both the first appearance and reappearing after the screen wakes should keep the edge half circle and the idle opacity directly, with no full icon popped up for 3 seconds first. */
    @Test fun edgeAutoHideStaysTuckedOnAppearAndScreenWake() {
        val service = DeviceSupport.service()
        val oldMode = flags.capsuleMode()
        val oldQuit = flags.quitRequested()
        val oldHideAtEdge = flags.capsuleHideAtEdge()
        val oldOpacity = flags.capsuleIdleOpacity()
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val revealLabel = tr(R.string.capsule_edge_reveal)
        fun readTuckState(): Pair<Boolean, Float> {
            var hidden = false
            var currentAlpha = 1f
            instrumentation.runOnMainSync {
                hidden = app.capsule.edgeHidden
                currentAlpha = app.capsule.alpha
            }
            return hidden to currentAlpha
        }
        try {
            DeviceSupport.sh("input keyevent 224")
            DeviceSupport.sh("wm dismiss-keyguard")
            flags.setCapsuleMode(CapsuleMode.Off)
            assertNotNull("capsule did not hide before test", pollUntil(5_000) { true.takeIf { !app.capsule.showing.value } })
            DeviceSupport.startTestActivity(Display.DEFAULT_DISPLAY, GestureTapTestActivity::class.java)
            assertNotNull("test page did not open", pollUntil(5_000) { findText(service, "taps:0") })
            flags.setQuitRequested(false)
            flags.setCapsuleIdleOpacity(CapsuleIdleOpacity.P40)
            flags.setCapsuleHideAtEdge(true)
            flags.setCapsuleMode(CapsuleMode.Always)
            instrumentation.runOnMainSync { app.capsule.resume() }
            assertNotNull("capsule did not show on start", pollUntil(15_000) { true.takeIf { app.capsule.showing.value } })

            val (initialHidden, initialAlpha) = readTuckState()
            assertTrue("capsule should appear tucked at edge without waiting 3s", initialHidden)
            assertEquals(CapsuleIdleOpacity.P40.alpha, initialAlpha, 0.001f)
            // The edge half circle and the dot share the same window (the whole thing is off screen, with only the half circle showing), so what is measured is the node of the half circle itself, not the window
            val edgeNode = pollUntil(5_000) { find(service, revealLabel) }
                ?: error("edge capsule reveal node not found on appear")
            val edgeBounds = android.graphics.Rect().also(edgeNode::getBoundsInScreen)
            assertTrue("half-circle should be narrower than tall: $edgeBounds", edgeBounds.width() < edgeBounds.height())
            assertNull("full idle ball should not appear on start", find(service, CapsuleCopy.IDLE))

            assertTrue("edge capsule was not clickable", click(service, revealLabel))
            assertNotNull("idle ball did not reveal on tap", pollUntil(5_000) { find(service, CapsuleCopy.IDLE) })
            assertFalse("capsule should no longer be edge-hidden after tap", readTuckState().first)

            DeviceSupport.sh("input keyevent 223")
            assertNotNull("screen did not turn off", pollUntil(5_000) { true.takeIf { !power.isInteractive && !app.capsule.showing.value } })

            DeviceSupport.sh("input keyevent 224")
            DeviceSupport.sh("wm dismiss-keyguard")
            assertNotNull("capsule did not resume after wake", pollUntil(10_000) { true.takeIf { power.isInteractive && app.capsule.showing.value } })

            val (wakeHidden, wakeAlpha) = readTuckState()
            assertTrue("capsule should stay tucked on screen wake without waiting 3s", wakeHidden)
            assertEquals(CapsuleIdleOpacity.P40.alpha, wakeAlpha, 0.001f)
            assertNotNull("edge capsule reveal node not found after wake", pollUntil(5_000) { find(service, revealLabel) })
            assertNull("full idle ball should not pop out on screen wake", find(service, CapsuleCopy.IDLE))

            assertTrue("edge capsule was not clickable after wake", click(service, revealLabel))
            assertNotNull("idle ball did not reveal on tap after wake", pollUntil(5_000) { find(service, CapsuleCopy.IDLE) })
            assertNotNull("revealed ball did not tuck again after idle delay", pollUntil(6_000) {
                true.takeIf { readTuckState().first && find(service, revealLabel) != null }
            })
        } finally {
            DeviceSupport.sh("input keyevent 224")
            DeviceSupport.sh("wm dismiss-keyguard")
            flags.setCapsuleIdleOpacity(oldOpacity)
            flags.setCapsuleHideAtEdge(oldHideAtEdge)
            flags.setCapsuleMode(oldMode)
            flags.setQuitRequested(oldQuit)
            instrumentation.runOnMainSync { app.capsule.resume() }
            instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }

    /** The screen bounds of the window of the first node that satisfies [match]; null if none. Overlay windows do not go through uiautomator, and only the own service can see them. */
    private fun windowBounds(service: ScreenAccessibility, match: (AccessibilityNodeInfo) -> Boolean): android.graphics.Rect? {
        for (window in service.windowsOn(Display.DEFAULT_DISPLAY)) {
            val root = window.root ?: continue
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var hit = false
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (node.isVisibleToUser && match(node)) {
                    hit = true
                    break
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
            }
            if (hit) return android.graphics.Rect().also { window.getBoundsInScreen(it) }
        }
        return null
    }

    /** The overlay of the own service is also in the window list; only nodes the user can see are looked for, and stale Compose trees in invisible windows do not count. */
    private fun find(service: ScreenAccessibility, description: String): AccessibilityNodeInfo? {
        for (window in service.windowsOn(Display.DEFAULT_DISPLAY)) {
            val root = window.root ?: continue
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (node.isVisibleToUser && node.contentDescription?.toString() == description) return node
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
            }
        }
        return null
    }

    private fun findText(service: ScreenAccessibility, text: String): AccessibilityNodeInfo? {
        for (window in service.windowsOn(Display.DEFAULT_DISPLAY)) {
            val root = window.root ?: continue
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                if (node.isVisibleToUser && node.text?.toString() == text) return node
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
            }
        }
        return null
    }

    private fun click(service: ScreenAccessibility, description: String): Boolean =
        find(service, description)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true

    /** Pixels in the middle of the page; avoids the status bar, the top capsule and the bottom navigation bar. */
    private fun screenshot(): IntArray {
        val bitmap = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot()
        try {
            val x = bitmap.width / 10
            val y = bitmap.height / 3
            val width = bitmap.width * 8 / 10
            val height = bitmap.height / 3
            return IntArray(width * height).also { bitmap.getPixels(it, 0, width, x, y, width, height) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun changedFraction(before: IntArray, after: IntArray): Float {
        if (before.size != after.size) return 1f
        var changed = 0
        for (i in before.indices) {
            val a = before[i]
            val b = after[i]
            val difference = maxOf(
                abs(((a shr 16) and 0xff) - ((b shr 16) and 0xff)),
                abs(((a shr 8) and 0xff) - ((b shr 8) and 0xff)),
                abs((a and 0xff) - (b and 0xff)),
            )
            if (difference > 32) changed++
        }
        return changed.toFloat() / before.size
    }
}
