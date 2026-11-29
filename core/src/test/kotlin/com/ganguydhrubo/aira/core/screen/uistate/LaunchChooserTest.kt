package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.tool.execute
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchChooserTest {
    private fun el(i: Int, name: String, clickable: Boolean = true) =
        UiElement("@e$i", "LinearLayout", name, 0, 0, listOf(100, 300 + i * 100, 900, 380 + i * 100), null, clickable, false, false)

    @Test fun optionsNamingTheAppAreAChoiceAndTheCloneIsMarked() {
        val window = listOf(el(1, "Choose an app to open", clickable = false), el(2, "Chat"), el(3, "Chat (Clone app)"), el(4, "Cancel"))
        val options = LaunchChooser.options("Chat", window, profiles = listOf("Clone app"))!!
        assertEquals(listOf(ChoiceOption("Chat", clone = false), ChoiceOption("Chat (Clone app)", clone = true)), options)
        // When the name of the other user is unknown: the one whose name is exactly the app name is the original, and the rest cannot be told
        assertEquals(listOf(false, null), LaunchChooser.options("Chat", window, emptyList())!!.map { it.clone })
        // Two items have exactly the same name (told apart only by a badge): list both, and do not say which is the original
        assertEquals(listOf(null, null), LaunchChooser.options("Chat", listOf(el(1, "Chat"), el(2, "Chat")), listOf("Clone app"))!!.map { it.clone })
    }

    @Test fun windowsThatOnlyMentionTheAppAreNotAChoice() {
        // The explanatory text of a permission dialog mentions the app name, but the buttons do not carry it: it is not asking which one to open
        val permission = listOf(el(1, "Allow Chat to send notifications?", clickable = false), el(2, "Allow"), el(3, "Don't allow"))
        assertNull(LaunchChooser.options("Chat", permission, emptyList()))
        assertNull(LaunchChooser.options("", listOf(el(1, "Chat")), emptyList()))
    }

    @Test fun parsesUsersAndPackages() {
        val users = AppProfiles.parseUsers("Users:\n\tUserInfo{0:Owner:c13} running\n\tUserInfo{128:Clone app:1030} running\n\tUserInfo{10:Guest:404}\n")
        assertEquals(listOf(UserProfile(0, "Owner", true), UserProfile(128, "Clone app", true), UserProfile(10, "Guest", false)), users)
        assertEquals(setOf("com.example.chat", "com.example.pay"), AppProfiles.parsePackages("package:com.example.chat\npackage:com.example.pay\r\n\nWARNING: x\n"))
        val clone = users[1]
        assertEquals(mapOf("com.example.chat" to listOf("Clone app")),
            AppProfiles.alsoIn(mapOf(clone to setOf("com.example.chat"))))
        assertEquals(listOf("user 11"), AppProfiles.alsoIn(mapOf(UserProfile(11, "", true) to setOf("a.b")))["a.b"])
    }

    @Test fun launchWithChooserIsSuccessWithTheChoice() = runTest {
        val choice = LaunchChoice("android", listOf(ChoiceOption("Chat", false), ChoiceOption("Chat (Clone app)", true)))
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok(chooser = choice)
        }
        val r = toolDispatcher(screen).execute(Part.ToolCall("l", "phone_launch_app", """{"package":"com.example.chat"}"""))
        assertEquals("true", r.content["ok"]!!.jsonPrimitive.content)
        val c = r.content["chooser"]!!.jsonObject
        assertEquals("android", c["package"]!!.jsonPrimitive.content)
        val options = c["options"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("Chat", "Chat (Clone app)"), options.map { it["label"]!!.jsonPrimitive.content })
        assertEquals(listOf("false", "true"), options.map { it["clone"]!!.jsonPrimitive.content })
        val hint = r.content["hint"]!!.jsonPrimitive.content
        assertTrue(hint, Feedback.format("launch.chooser", "pkg" to choice.packageName) in hint)
        assertFalse("app_switched" in r.content)
    }
}
