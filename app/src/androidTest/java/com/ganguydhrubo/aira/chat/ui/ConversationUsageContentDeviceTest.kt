package com.ganguydhrubo.aira.chat.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ListedModel
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.settings.AesGcmKeyCipher
import com.ganguydhrubo.aira.settings.ModelChoice
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderConfig
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.connect
import com.ganguydhrubo.aira.settings.ensureConfig
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/**
 * Usage panel body: when a main model is chosen it shows the current model and the balance of its provider, and tapping "View token usage" both closes the panel and sends a jump;
 * when this conversation has its own main model, what is shown is the model of this conversation.
 */
@RunWith(AndroidJUnit4::class)
class ConversationUsageContentDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val caps = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)
    private val dismissed = AtomicBoolean(false)
    private val opened = AtomicBoolean(false)

    private fun store(): ProviderStore {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return ProviderStore(tmp.root, AesGcmKeyCipher { key })
    }

    /** Connects a provider that has only one model; returns (provider, model config id). */
    private fun ProviderStore.oneModel(name: String, host: String, model: String): Pair<Provider, String> {
        val p = connect(name, ProviderConfig.Kind.OpenAiCompat, "https://$host.test/v1", "key", listOf(ListedModel(model)))
        return p to ensureConfig(p.id, model, caps)!!
    }

    private fun show(store: ProviderStore?) {
        compose.setContent {
            AiraTheme(dark = false) {
                ConversationUsageContent(null, onDismiss = { dismissed.set(true) }, onOpenUsage = { opened.set(true) }, store = store)
            }
        }
    }

    @Test
    fun selectedMainModelShowsItsProviderAllowanceAndTheLinkJumpsToUsage() {
        val s = store()
        val provider = s.connect("Test provider", ProviderConfig.Kind.OpenAiCompat, "https://example.test/v1", "key-1",
            listOf(ListedModel("m-x")))
        assertTrue(s.use(ModelRole.Main, provider.id, "m-x", caps))
        show(s)
        compose.onNodeWithText("Current model").assertIsDisplayed()
        compose.onNodeWithText("Test provider").assertIsDisplayed()
        // The provider address in the temp directory cannot be reached for the balance query: honestly mark it as not connected to allowance lookup, and do not guess a number
        compose.onNodeWithText("Allowance lookup unavailable for this connection").assertIsDisplayed()
        compose.onNodeWithTag("conversation-usage-open-detail").assertIsDisplayed().performClick()
        assertTrue(dismissed.get())
        assertTrue(opened.get())
    }

    @Test
    fun conversationOverrideShowsTheConversationsOwnModelNotTheGlobalOne() {
        val s = store()
        val global = s.oneModel("Global provider", "global", "m-x").first
        assertTrue(s.use(ModelRole.Main, global.id, "m-x", caps))
        val ownConfig = s.oneModel("Conversation provider", "own", "m-y").second
        val override = mutableStateOf<ModelChoice?>(null)
        compose.setContent {
            AiraTheme(dark = false) {
                ConversationUsageContent(null, onDismiss = {}, onOpenUsage = {}, store = s, mainOverride = override.value)
            }
        }

        // Follow global: shows the global main model and its provider
        compose.onNodeWithText("m-x").assertIsDisplayed()
        compose.onNodeWithText("Global provider").assertIsDisplayed()
        // This conversation picked m-y separately in the main-model entry: the panel switches to it and its provider, and the global one no longer appears
        compose.runOnIdle { override.value = ModelChoice.Model(ownConfig) }
        compose.onNodeWithText("m-y").assertIsDisplayed()
        compose.onNodeWithText("Conversation provider").assertIsDisplayed()
        compose.onNodeWithText("m-x").assertDoesNotExist()
        compose.onNodeWithText("Global provider").assertDoesNotExist()
    }

    @Test
    fun withoutAMainModelTheSectionHidesButTheUsageLinkStays() {
        show(store())
        compose.onNodeWithText("Current model").assertDoesNotExist()
        compose.onNodeWithTag("conversation-usage-open-detail").assertIsDisplayed()
    }
}
