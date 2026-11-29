package com.ganguydhrubo.aira.personal

import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.core.personal.PersonalMessage
import com.ganguydhrubo.aira.core.personal.PersonalTask
import com.ganguydhrubo.aira.core.personal.PersonalSystemException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class PersonalSystemTextTest {
    @Test fun stopErrorsTranslateKnownFailuresAndPreserveOtherMessages() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun context(locale: Locale) = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(locale) })
        val english = context(Locale.ENGLISH)
        val japanese = context(Locale.JAPANESE)
        val known = PersonalSystemException("stop_not_ready", "The task is not ready or has already ended. Open the task to check its details.")
        assertNotEquals(personalStopErrorText(english, known), personalStopErrorText(japanese, known))
        assertNotEquals(known.message, personalStopErrorText(japanese, known))
        assertNotEquals(personalStopErrorText(english, Exception()), personalStopErrorText(japanese, Exception()))
        assertEquals("external error", personalStopErrorText(english, Exception("external error")))
    }

    @Test fun taskAmendmentLocalizesOnlyTheSystemPrefix() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun context(locale: Locale) = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(locale) })
        val english = context(Locale.ENGLISH)
        val japanese = context(Locale.JAPANESE)
        val task = PersonalTask("task", "conversation", "title", "goal", "source", 0,
            detail = "Amendment: Amendment: user original", detailSystemType = "task_amendment")
        assertEquals("Additional instruction: Amendment: user original", task.displayDetail(english))
        assertNotEquals(task.displayDetail(english), task.displayDetail(japanese))
        assertEquals(task.detail, task.copy(detailSystemType = null).displayDetail(english))
        assertEquals("external content", task.copy(detail = "external content", detailSystemType = null).displayDetail(english))
    }

    @Test fun systemMessagesFollowLanguageWithoutChangingUnmarkedText() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        fun context(locale: Locale) = base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(locale) })
        val english = context(Locale.ENGLISH)
        val japanese = context(Locale.JAPANESE)
        val text = "This reply timed out. Existing tasks will not be redone because of it; you can keep sending messages."
        val message = PersonalMessage("id", "assistant", text, 0, systemType = "timeout")
        assertNotEquals(message.displayText(english), message.displayText(japanese))
        assertNotEquals(text, message.displayText(japanese))
        assertEquals(text, message.copy(systemType = null).displayText(english))
        assertEquals(text, message.copy(systemType = "future_type").displayText(english))
        assertEquals(text, message.text)

        val task = PersonalTask("task", "conversation", "title", "goal", "source", 0,
            detail = "Waiting to start", result = "real result", detailSystemType = "waiting")
        assertNotEquals(task.displayDetail(english), task.displayDetail(japanese))
        assertEquals("real result", task.displayResult(english))
        val cancelled = task.copy(result = "Cancelled", resultSystemType = "task_cancelled")
        assertNotEquals(cancelled.displayResult(english), cancelled.displayResult(japanese))
        assertEquals("Cancelled", cancelled.copy(resultSystemType = null).displayResult(english))
        assertEquals("Waiting to start", task.detail)
    }
}
