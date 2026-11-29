package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VisibleTextTest {
    @Test fun keepsOnlyVisibleTextMissingFromTreeAndNeverReturnsPasswordField() {
        val screen = ScreenSnapshot("p1", "com.example", listOf(
            UiElement("@e1", "TextView", "Search", 500, 80, listOf(450, 50, 550, 100), null, true, false, false),
            UiElement("@e2", "EditText", "", 500, 900, listOf(100, 850, 900, 950), null, false, true, false, secret = true),
        ), 1080, 2400)
        val lines = VisibleText.missing(screen, listOf(
            VisibleTextLine("Search", listOf(460, 60, 540, 95)),
            VisibleTextLine("Moved to tomorrow afternoon", listOf(150, 400, 720, 450)),
            VisibleTextLine("Moved to tomorrow afternoon", listOf(152, 402, 718, 448)),
            VisibleTextLine("123456", listOf(200, 875, 600, 925)),
        ))
        assertEquals(listOf("Moved to tomorrow afternoon"), lines.map { it.text })
    }

    @Test fun phoneObservationShowsOcrOnlyTextWithoutSendingAnImage() = runTest {
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("p1", "com.example", listOf(
                UiElement("@e1", "TextView", "Group chat", 500, 80, listOf(400, 40, 600, 110), null, false, false, false),
            ), 1080, 2400)
            override suspend fun readVisibleText() = listOf(
                VisibleTextLine("Group chat", listOf(420, 55, 580, 100)),
                VisibleTextLine("Moved to tomorrow afternoon", listOf(150, 400, 720, 450)),
            )
        }
        val result = toolDispatcher(screen).executeRead(Part.ToolCall("o", "phone_observe", "{}"))
        val shown = result.content["visibleText"].toString()
        assertTrue(shown, "Moved to tomorrow afternoon" in shown)
        assertTrue(shown, "Group chat" !in shown)
        assertEquals(null, result.image)
    }
}
