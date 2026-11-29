package com.ganguydhrubo.aira.core.device.access

import com.ganguydhrubo.aira.core.model.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AppClassifierTest {
    @Test fun ignoresInventedPackagesAndUnknownCategories() {
        val parsed = AppClassifier.parse("""[{"package":"bank","category":"Finance","reason":"Bank"},{"package":"invented","category":"Game"},{"package":"other","category":"invalid"}]""", setOf("bank", "other"))
        assertEquals(setOf("bank", "other"), parsed.keys)
        assertEquals(AppCategory.Finance, parsed["bank"]?.category)
        assertEquals(AppCategory.Unknown, parsed["other"]?.category)
    }

    @Test fun malformedReplyDoesNotProducePermissions() {
        assertTrue(AppClassifier.parse("not json", setOf("bank")).isEmpty())
        assertNull(AppAccessState(classifications = mapOf("bank" to AppClassification(AppCategory.Finance))).denial("bank"))
    }

    /** The classification reason is written in the interface language: the language is handed to the model together with the apps to classify, and is not hard-coded in the prompt. */
    @Test fun reasonLanguageIsSentWithTheApps() = runTest {
        val model = RecordingModel("""[{"package":"bank","category":"Finance","reason":"Banking app"}]""")
        val parsed = AppClassifier(model, language = "English").classify(listOf("bank" to "Bank App"))
        assertEquals(AppCategory.Finance, parsed["bank"]?.category)
        assertTrue("language missing in ${model.user}", model.user.contains("\"language\":\"English\""))
        assertTrue("apps missing in ${model.user}", model.user.contains("\"package\":\"bank\""))
        assertTrue("classification rules missing from system prompt", model.system.contains("Classify Android applications"))
    }

    /** Changing the language only changes the language of the reason, and the classification result itself stays the same. */
    @Test fun languageOnlyChangesTheReasonLanguage() = runTest {
        val reply = """[{"package":"bank","category":"Finance","reason":"Banco"}]"""
        val zh = AppClassifier(RecordingModel(reply), language = "Spanish").classify(listOf("bank" to "Banco"))
        val en = AppClassifier(RecordingModel(reply), language = "English").classify(listOf("bank" to "Bank"))
        assertEquals(zh.mapValues { it.value.category }, en.mapValues { it.value.category })
    }

    private class RecordingModel(private val reply: String) : ChatModel {
        var system: String = ""
        var user: String = ""
        override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8_000, reasoning = false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            this.system = system
            user = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("") { it.text }
            return ModelReply(listOf(Part.Text(reply)), StopReason.EndTurn, null)
        }
    }
}
