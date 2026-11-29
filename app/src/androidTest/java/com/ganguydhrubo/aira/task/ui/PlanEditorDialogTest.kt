package com.ganguydhrubo.aira.task.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import android.util.Log
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.core.trigger.TriggerDefinition
import com.ganguydhrubo.aira.core.trigger.DEEPSEEK_OFF_PEAK_WINDOWS
import com.ganguydhrubo.aira.core.trigger.ExecutionWindow
import com.ganguydhrubo.aira.core.trigger.toPlanDraft
import com.ganguydhrubo.aira.core.trigger.newPlanDraft
import com.ganguydhrubo.aira.i18n.uiLocale
import kotlin.system.measureTimeMillis
import com.ganguydhrubo.aira.core.trigger.TriggerWindowState
import com.ganguydhrubo.aira.task.FileTriggerStore
import com.ganguydhrubo.aira.task.TriggerRuntime
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID
import com.ganguydhrubo.aira.settings.ui.models.pick
import com.ganguydhrubo.aira.settings.ui.models.use

@RunWith(AndroidJUnit4::class)
class PlanEditorDialogTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createComposeRule()

    private fun show(original: TriggerDefinition? = null, saved: MutableList<TriggerDefinition>) {
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) {
                PlanEditorDialog(original, "new-thread", onDismiss = {}, onSave = saved::add, use24Hour = use24Hour)
            }
        }
    }

    private var use24Hour = true

    @Test fun multipleDailyClocksShowThreeOccurrencesAndSurviveEditing() {
        val original = TriggerDefinition("multi", "owner", "Daily reminder", System.currentTimeMillis() + 3_600_000,
            calendarTime = "08:00", calendarZone = "Asia/Shanghai", reminderText = "Daily reminder")
        val saved = mutableListOf<TriggerDefinition>()
        show(original, saved)
        // Add two more daily times via the time picker
        compose.onNodeWithTag("plan-editor-clock-add").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-time-ok").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-clock-add").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-time-ok").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-preview-2").performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        java.io.File(context.getExternalFilesDir(null), "schedule357-preview.png").outputStream().use {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        image.recycle()
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("multi", saved.single().id)
        assertEquals("owner", saved.single().threadId)
        assertEquals(listOf("08:00", "09:00", "10:00"), saved.single().calendarClocks())
    }

    @Test fun createsFromVisibleFormWithThreePreviewTimes() {
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)

        compose.onNodeWithTag("plan-editor-content").performTextInput("Check the weather")
        compose.onNodeWithTag("plan-editor-preview-0").assertExists()
        compose.onNodeWithTag("plan-editor-interval").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-interval-minutes").performScrollTo().performTextClearance()
        compose.onNodeWithTag("plan-editor-interval-minutes").performTextInput("90")
        compose.onNodeWithTag("plan-editor-preview-2").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)

        val plan = saved.single()
        assertEquals("Check the weather", plan.goal)
        assertEquals("new-thread", plan.threadId)
        assertNotEquals("new-thread", plan.id)
        assertEquals(90 * 60_000L, plan.intervalMs)
    }

    @Test fun editsExistingPlanWithoutChangingOwnership() {
        val original = TriggerDefinition(
            "existing-id", "existing-thread", "Old task",
            Instant.parse("2099-01-01T00:00:00Z").toEpochMilli(),
            conditionGoal = "Already prepared",
        )
        val saved = mutableListOf<TriggerDefinition>()
        show(original, saved)

        compose.onNodeWithTag("plan-editor-content").performTextClearance()
        compose.onNodeWithTag("plan-editor-content").performTextInput("New task")
        compose.onNodeWithTag("plan-editor-daily").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)

        val plan = saved.single()
        assertEquals("existing-id", plan.id)
        assertEquals("existing-thread", plan.threadId)
        assertEquals("New task", plan.goal)
        assertEquals("09:00", plan.calendarTime)
        assertEquals("Already prepared", plan.conditionGoal)
    }

    @Test fun switchingToFixedReminderRemovesCondition() {
        val original = TriggerDefinition(
            "existing-id", "existing-thread", "Old task",
            Instant.parse("2099-01-01T00:00:00Z").toEpochMilli(),
            conditionGoal = "Already prepared",
        )
        val saved = mutableListOf<TriggerDefinition>()
        show(original, saved)

        compose.onNodeWithTag("plan-editor-reminder").performClick()
        compose.onNodeWithTag("plan-editor-condition").assertDoesNotExist()
        compose.onNodeWithTag("plan-editor-save").performClick()

        val plan = saved.single()
        assertEquals("Old task", plan.reminderText)
        assertEquals("Old task", plan.goal)
        assertNull(plan.conditionGoal)
    }

    @Test fun deepSeekOffPeakCanBeSelectedAndSaved() {
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)
        compose.onNodeWithTag("plan-editor-content").performTextInput("Check the weather")
        compose.onNodeWithTag("plan-editor-window-off-peak").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)

        assertEquals("UTC", saved.single().executionWindowZone)
        assertEquals(DEEPSEEK_OFF_PEAK_WINDOWS, saved.single().executionWindows)
    }

    @Test fun customExecutionWindowCanCrossMidnight() {
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)
        compose.onNodeWithTag("plan-editor-content").performTextInput("Check the weather")
        compose.onNodeWithTag("plan-editor-window-custom").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-window-zone").performScrollTo().performTextClearance()
        compose.onNodeWithTag("plan-editor-window-zone").performTextInput("Asia/Shanghai")
        compose.onNodeWithTag("plan-editor-window-start").performScrollTo().performTextClearance()
        compose.onNodeWithTag("plan-editor-window-start").performTextInput("23:00")
        compose.onNodeWithTag("plan-editor-window-end").performTextClearance()
        compose.onNodeWithTag("plan-editor-window-end").performTextInput("03:00")
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(listOf(ExecutionWindow(23 * 60, 3 * 60)), saved.single().executionWindows)
        assertEquals("Asia/Shanghai", saved.single().executionWindowZone)
        assertEquals(saved.single().executionWindowZone, saved.single().toPlanDraft().zone)
    }

    /**
     * A new (or copied) one-time plan whose time has passed: saving is not allowed, a hint says it can be moved to the same time tomorrow, and after that it can be saved.
     * Only the new time is checked: when an existing plan is edited and the time is unchanged, the core deliberately lets it through (see the next one), so a newly created draft is used here.
     */
    @Test fun pastOneShotTimeStaysInEditorUntilMovedToTomorrow() {
        val past = newPlanDraft(System.currentTimeMillis() - 3 * 3_600_000).copy(content = "Test")
        val saved = mutableListOf<TriggerDefinition>()
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) {
                PlanEditorDialog(null, "new-thread", onDismiss = {}, onSave = saved::add, initialDraft = past, use24Hour = true)
            }
        }
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-error").performScrollTo().assertExists()
        assertTrue(saved.isEmpty())

        compose.onNodeWithTag("plan-editor-use-tomorrow").performScrollTo().performClick()
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        val plan = saved.single()
        assertTrue(plan.nextAtMs > System.currentTimeMillis())
        assertEquals("new-thread", plan.threadId)
    }

    /** Edit a one-time plan that is already past, with the time unchanged: it can still be saved as usual (the core does not check "in the future" for edits with unchanged time), and the thread stays the same. */
    @Test fun editingPastOneShotWithoutChangingTimeStillSaves() {
        val past = System.currentTimeMillis() - 3_600_000
        val original = TriggerDefinition("past-id", "past-thread", "Test", past)
        val saved = mutableListOf<TriggerDefinition>()
        show(original, saved)
        compose.onNodeWithTag("plan-editor-use-tomorrow").performScrollTo().assertExists()
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        val plan = saved.single()
        assertEquals(past, plan.nextAtMs)
        assertEquals("past-thread", plan.threadId)
    }

    /** The quick time is counted from the moment of tapping: "In 15 minutes" lands 14-16 minutes after now. */
    @Test fun quickChipUsesTheTimeOfTheTap() {
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)
        compose.onNodeWithTag("plan-editor-content").performTextInput("Test")
        val before = System.currentTimeMillis()
        compose.onNodeWithTag("plan-quick-15m").performScrollTo().performClick()
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        val delta = saved.single().nextAtMs - before
        assertTrue("$delta", delta in 14 * 60_000L..16 * 60_000L)
    }

    /** Adding a time needs no typing: by default one hour after the last time, and after adding it can still be deleted with the cross. */
    @Test fun clockChipsAddAndRemoveTimesWithoutTyping() {
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)
        compose.onNodeWithTag("plan-editor-content").performTextInput("Check the weather")
        compose.onNodeWithTag("plan-editor-daily").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-clock-add").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-ok").performClick()
        compose.onNodeWithTag("plan-editor-clock-0").assertTextContains("09:00", substring = true)
        compose.onNodeWithTag("plan-editor-clock-1").assertTextContains("10:00", substring = true)
        compose.onNodeWithTag("plan-editor-clock-remove-1").performScrollTo().performClick()
        compose.onNodeWithTag("plan-editor-clock-1").assertDoesNotExist()
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(listOf("09:00"), saved.single().calendarClocks())
    }

    /** When the system uses 12-hour time: English puts the AM/PM wheel after the hour, and choosing "8:30 PM" saves 20:30. */
    @Test fun twelveHourPickerFollowsTheLanguageAndSavesTwentyFourHourClock() {
        use24Hour = false
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)
        compose.onNodeWithTag("plan-editor-content").performTextInput("Test")
        compose.onNodeWithTag("plan-editor-daily").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-clock-0").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-hour").assertDoesNotExist()
        val period = compose.onNodeWithTag("plan-time-ampm").fetchSemanticsNode().boundsInRoot
        val hour = compose.onNodeWithTag("plan-time-hour12").fetchSemanticsNode().boundsInRoot
        assertTrue(period.left > hour.left)
        compose.onNodeWithTag("plan-time-ampm-1").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-hour12-7").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-minute-30").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-ok").performClick()
        compose.onNodeWithTag("plan-editor-clock-0").assertTextContains("8:30", substring = true)
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("20:30"), saved.single().calendarClocks())
    }

    /** The time zone can be searched by offset: "+9" lists only +9 zones, and after choosing Tokyo the plan is saved with the Tokyo time zone. */
    @Test fun timezonePickerSearchesByOffsetAndSavesTheZone() {
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)
        compose.onNodeWithTag("plan-editor-content").performTextInput("Test")
        compose.onNodeWithTag("plan-editor-daily").performSemanticsAction(SemanticsActions.OnClick)
        // First build this language's time zone index on the test thread (the editor also warms up the same one in the background when it opens),
        // so the picker gets a ready index when it opens and no longer waits on a background thread with a timeout; the time spent building the index on a real device is also written to the log.
        val buildMs = measureTimeMillis { PlanZoneIndex.get(uiLocale()) }
        Log.i("PlanEditorDialogTest", "zone index ready in $buildMs ms")
        compose.onNodeWithTag("plan-editor-zone").performScrollTo().performClick()
        compose.onNodeWithTag("plan-zone-list").assertExists()
        compose.onNodeWithTag("plan-zone-search").performTextInput("+9")
        compose.onNodeWithTag("plan-zone-Europe/London").assertDoesNotExist()
        // The list is lazy-loaded and Tokyo may not be on the first screen: scroll to it by key and then tap.
        compose.onNodeWithTag("plan-zone-list").performScrollToKey("Asia/Tokyo")
        compose.onNodeWithTag("plan-zone-Asia/Tokyo").performClick()
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("Asia/Tokyo", saved.single().calendarZone)
    }

    @Test fun swipingWheelSavesTheCenteredMinuteAndCancelKeepsIt() {
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)
        compose.onNodeWithTag("plan-editor-content").performTextInput("Test")
        compose.onNodeWithTag("plan-editor-daily").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-clock-0").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-minute").performTouchInput { swipeUp() }
        compose.waitForIdle()
        val center = compose.onNodeWithTag("plan-time-minute").fetchSemanticsNode().boundsInRoot.center.y
        val minute = (0..59).minBy { index ->
            kotlin.math.abs(compose.onNodeWithTag("plan-time-minute-$index").fetchSemanticsNode().boundsInRoot.center.y - center)
        }
        assertTrue(minute > 0)
        compose.onNodeWithTag("plan-time-ok").performClick()
        val selected = "09:%02d".format(java.util.Locale.ROOT, minute)
        compose.onNodeWithTag("plan-editor-clock-0").assertTextContains(selected, substring = true)
        compose.onNodeWithTag("plan-editor-clock-0").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-hour-23").performScrollTo().performClick()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("plan-editor-clock-0").assertTextContains(selected, substring = true)
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(selected), saved.single().calendarClocks())
    }

    @Test fun editingWeeklyClockToDuplicateKeepsOneSavedTime() {
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)
        compose.onNodeWithTag("plan-editor-content").performTextInput("Test")
        compose.onNodeWithTag("plan-editor-weekly").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-clock-add").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-ok").performClick()
        compose.onNodeWithTag("plan-editor-clock-1").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-hour-9").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-minute-0").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-ok").performClick()
        compose.onNodeWithTag("plan-editor-clock-0").assertTextContains("09:00", substring = true)
        compose.onNodeWithTag("plan-editor-clock-1").assertDoesNotExist()
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("09:00"), saved.single().calendarClocks())
        assertEquals(1, saved.single().calendarDays.size)
    }

    /** The first run uses the two tap areas of date + time: the chosen 23:59 must be written back to the draft and shown on the time block. */
    @Test fun dateAndTimePickersWriteTheFirstRunTime() {
        val saved = mutableListOf<TriggerDefinition>()
        show(saved = saved)
        compose.onNodeWithTag("plan-editor-content").performTextInput("Check the weather")
        compose.onNodeWithTag("plan-editor-first-date-pick").performClick()
        compose.onNodeWithTag("plan-date-picker").assertExists()
        compose.onNodeWithTag("plan-date-ok").performClick()
        compose.onNodeWithTag("plan-editor-first-time-pick").performClick()
        compose.onNodeWithTag("plan-time-hour-23").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-minute-59").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-ok").performClick()

        compose.onNodeWithTag("plan-editor-first-time-pick").assertTextContains("23:59", substring = true)
    }

    @Test fun clockPickerWorksInDarkRtlWithLargeText() {
        val saved = mutableListOf<TriggerDefinition>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalDensity provides Density(density.density, fontScale = 1.5f),
            ) {
                AiraTheme(dark = true, reduceMotion = true) {
                    PlanEditorDialog(null, "new-thread", onDismiss = {}, onSave = saved::add, use24Hour = true)
                }
            }
        }
        compose.onNodeWithTag("plan-editor-content").performTextInput("Test")
        compose.onNodeWithTag("plan-editor-daily").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("plan-editor-clock-add").performScrollTo().performClick()
        val hour = compose.onNodeWithTag("plan-time-hour").fetchSemanticsNode().boundsInRoot
        val minute = compose.onNodeWithTag("plan-time-minute").fetchSemanticsNode().boundsInRoot
        assertTrue(hour.left < minute.left)
        compose.onNodeWithTag("plan-time-hour-23").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-minute-59").performScrollTo().performClick()
        compose.onNodeWithTag("plan-time-ok").assertIsDisplayed().performClick()
        compose.onNodeWithTag("plan-editor-clock-1").assertTextContains("23:59", substring = true)
        compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("09:00", "23:59"), saved.single().calendarClocks())
    }

    @Test fun plansPageShowsExecutionWindowDeferredTime() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val goal = "Run window test $id"
        val plan = TriggerDefinition(
            id, "window-list-$id", goal, Instant.parse("2099-01-01T02:00:00Z").toEpochMilli(),
            executionWindowZone = "UTC", executionWindows = listOf(ExecutionWindow(10 * 60, 11 * 60)),
        )
        // Same format as the plans page: the date in the UI language + the system's 12/24-hour setting
        val is24Hour = android.text.format.DateFormat.is24HourFormat(context)
        fun format(ms: Long) = formatPlanTime(ms, is24Hour)
        try {
            TriggerRuntime.schedule(context, plan)
            compose.setContent {
                AiraTheme(dark = false, reduceMotion = true) {
                    PlansScreen(context, onBack = {}, onOpenConversation = {})
                }
            }

            compose.onNodeWithText(format(plan.executionAtOrAfter(plan.nextAtMs)), substring = true)
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(format(plan.nextAtMs), substring = true).assertDoesNotExist()
        } finally {
            TriggerRuntime.remove(context, id)
        }
    }

    @Test fun plansPageDoesNotShowPastDeferredTimeForDueOneShot() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val goal = "Due run window test $id"
        val before = System.currentTimeMillis()
        val plan = TriggerDefinition(
            id, "due-window-list-$id", goal, before - 3_600_000,
            executionWindowZone = "UTC", executionWindows = listOf(ExecutionWindow(0, 24 * 60)),
        )
        // Same format as the plans page: the date in the UI language + the system's 12/24-hour setting
        val is24Hour = android.text.format.DateFormat.is24HourFormat(context)
        fun format(ms: Long) = formatPlanTime(ms, is24Hour)
        try {
            TriggerRuntime.schedule(context, plan)
            compose.setContent {
                AiraTheme(dark = false, reduceMotion = true) {
                    PlansScreen(context, onBack = {}, onOpenConversation = {})
                }
            }
            val currentTimes = listOf(before, System.currentTimeMillis()).map(::format).distinct()

            assertTrue(currentTimes.any { text ->
                runCatching { compose.onNodeWithText(text, substring = true).assertExists() }.isSuccess
            })
            compose.onNodeWithText(format(plan.nextAtMs), substring = true).assertDoesNotExist()
        } finally {
            TriggerRuntime.remove(context, id)
        }
    }

    @Test fun plansPageHasManualCreationEntry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            AiraTheme(dark = false, reduceMotion = true) {
                PlansScreen(context, onBack = {}, onOpenConversation = {})
            }
        }

        compose.onNodeWithContentDescription("New scheduled task").performClick()
        compose.onNodeWithTag("plan-editor-content").assertIsDisplayed()
    }

    @Test fun plansPageShowsRecordedRunsInTheSelectedPlansMenu() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val goal = "Run history test $id"
        val now = System.currentTimeMillis()
        val store = FileTriggerStore(File(context.filesDir, "triggers-v3.json"))
        try {
            store.upsert(TriggerDefinition(id, "history-$id", goal, now + 3_600_000, intervalMs = 60_000))
            val earlier = checkNotNull(store.claimNow(id, now - 3_600_000))
            store.mark(earlier.key, TriggerWindowState.Failed)
            val latest = checkNotNull(store.claimNow(id, now))
            store.mark(latest.key, TriggerWindowState.Delivered)
            compose.setContent {
                AiraTheme(dark = false, reduceMotion = true) {
                    PlansScreen(context, onBack = {}, onOpenConversation = {})
                }
            }

            compose.onNodeWithText(goal).performScrollTo().performClick()
            compose.onNodeWithText("Run history").performClick()
            compose.onNodeWithText("Got it").assertIsDisplayed()
            compose.onNodeWithText("Failed").assertIsDisplayed()
        } finally {
            TriggerRuntime.remove(context, id)
        }
    }

    @Test fun copyFromPlanMenuSavesAnIndependentPausedPlan() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        val goal = "Copy plan test $id"
        val original = TriggerDefinition(id, "copy-test-$id", goal, System.currentTimeMillis() + 86_400_000)
        try {
            TriggerRuntime.schedule(context, original)
            compose.setContent {
                AiraTheme(dark = false, reduceMotion = true) {
                    PlansScreen(context, onBack = {}, onOpenConversation = {})
                }
            }
            compose.onNodeWithText(goal).performScrollTo().performClick()
            compose.onNodeWithText("Copy as new plan").performClick()
            compose.onNodeWithTag("plan-editor-save").performSemanticsAction(SemanticsActions.OnClick)

            val plans = TriggerRuntime.list(context).filter { it.threadId == original.threadId }
            assertEquals(original, plans.single { it.id == id })
            val copy = plans.single { it.id != id }
            assertEquals(goal, copy.goal)
            assertEquals(false, copy.enabled)
        } finally {
            TriggerRuntime.list(context).filter { it.threadId == original.threadId }
                .forEach { TriggerRuntime.remove(context, it.id) }
        }
    }
}
