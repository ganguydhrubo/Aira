package com.ganguydhrubo.aira.voice.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.voice.model.VoiceAccountResolver
import com.ganguydhrubo.aira.voice.model.VoiceAdapterRegistry
import com.ganguydhrubo.aira.voice.model.VoiceCatalogBackend
import com.ganguydhrubo.aira.voice.model.VoiceCatalogStore
import com.ganguydhrubo.aira.voice.model.VoiceCredentialStore
import com.ganguydhrubo.aira.voice.model.VoiceModelEnvironment
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import com.ganguydhrubo.aira.settings.ui.models.edit

/** The voice model catalog page: system models and capability badges are visible, and adding / editing / deleting one's own models works. */
@RunWith(AndroidJUnit4::class)
class VoiceCatalogScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()

    private fun show(): VoiceModelEnvironment {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val catalog = VoiceCatalogStore(
            object : VoiceCatalogBackend {
                override fun read(): String? = null
                override fun write(value: String): Boolean = true
            },
            migrated = true,
        )
        val credentials = VoiceCredentialStore.create(context)
        val environment = VoiceModelEnvironment(
            catalog = catalog,
            accountResolver = VoiceAccountResolver(ProviderStore.get(context), credentials),
            registry = VoiceAdapterRegistry(),
            credentials = credentials,
            credentialStore = credentials,
        )
        compose.setContent { VoiceCatalogScreen(environment, onBack = {}) }
        return environment
    }

    @Test fun catalogListsSystemModelWithCapabilityBadge() {
        show()
        compose.onNodeWithTag("voice-model-system-stt").assertExists()
        compose.onNodeWithTag("voice-cap-stt-system-stt").assertExists()
    }

    @Test fun addEditAndDeleteSelfHostedModel() {
        show()
        val modelId = "test-" + UUID.randomUUID().toString().substring(0, 8)

        // Add
        compose.onNodeWithTag("voice-catalog-add").performClick()
        compose.onNodeWithTag("voice-catalog-service-name").performTextInput("Local service")
        compose.onNodeWithTag("voice-catalog-model-id").performTextInput(modelId)
        compose.onNodeWithTag("voice-catalog-display-name").performTextInput("Test model")
        compose.onNodeWithTag("voice-catalog-cap-stt").performClick()
        compose.onNodeWithTag("voice-catalog-save-unverified").performClick()
        compose.onNodeWithTag("voice-model-$modelId").assertExists()
        compose.onNodeWithTag("voice-cap-stt-$modelId").assertExists()

        // Edit
        compose.onNodeWithTag("voice-model-edit-$modelId").performClick()
        compose.onNodeWithTag("voice-catalog-display-name").performTextClearance()
        compose.onNodeWithTag("voice-catalog-display-name").performTextInput("Test model X")
        compose.onNodeWithTag("voice-catalog-save-unverified").performClick()
        compose.onNodeWithText("Test model X").assertExists()

        // Delete
        compose.onNodeWithTag("voice-model-delete-$modelId").performClick()
        compose.onNodeWithTag("voice-catalog-delete-confirm").performClick()
        compose.onNodeWithTag("voice-model-$modelId").assertDoesNotExist()
    }
}
