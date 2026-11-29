package com.ganguydhrubo.aira.settings.ui.models

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.EnglishUi
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.model.Capabilities
import com.ganguydhrubo.aira.core.model.ListedModel
import com.ganguydhrubo.aira.core.model.ModelRole
import com.ganguydhrubo.aira.core.model.OpenAiServiceTier
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.settings.AesGcmKeyCipher
import com.ganguydhrubo.aira.settings.ModelContextSettings
import com.ganguydhrubo.aira.settings.Provider
import com.ganguydhrubo.aira.settings.ProviderConfig
import com.ganguydhrubo.aira.settings.ProviderPresets
import com.ganguydhrubo.aira.settings.ProviderStore
import com.ganguydhrubo.aira.settings.RoleChoice
import com.ganguydhrubo.aira.settings.RoleChoices
import com.ganguydhrubo.aira.settings.TtsProtocol
import com.ganguydhrubo.aira.settings.VoiceChoice
import com.ganguydhrubo.aira.settings.VoiceSettings
import com.ganguydhrubo.aira.settings.connect
import com.ganguydhrubo.aira.settings.modelFor
import com.ganguydhrubo.aira.ui.theme.AiraTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import com.ganguydhrubo.aira.settings.ui.UsageCopy
import com.ganguydhrubo.aira.setup.ui.WelcomeCopy
import com.ganguydhrubo.aira.setup.ui.WelcomeScreen
import com.ganguydhrubo.aira.ui.appString
import com.ganguydhrubo.aira.ui.awaitOne
import com.ganguydhrubo.aira.voice.ui.VoiceModelContent

/** The welcome page, the configure-model page (shared by onboarding and settings), the choose-purpose page, provider details, all models and the "Use as" panel (fake data only, no network). */
@RunWith(AndroidJUnit4::class)
class ModelSetupScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val englishUi = EnglishUi()

    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val calls = mutableListOf<String>()
    private val caps = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)

    private val actions = ModelSetupActions(
        selectPreset = { calls += "preset $it" }, testAndSave = { calls += "test" }, openForm = { calls += "open form" },
        saveUntested = { calls += "save untested" },
        openProvider = { calls += "provider $it" }, pickRole = { calls += "role $it" }, next = { calls += "next" },
        openUsage = { calls += "usage" }, openDecision = { calls += "decision" }, openSignIn = { calls += "signin $it" },
    )

    private val form = AddForm.of(ProviderPresets.all.first()).copy(apiKey = "sk")
    private val deepseek = Provider("p1", "DeepSeek", ProviderConfig.Kind.OpenAiCompat, "https://api.deepseek.com",
        listOf(ListedModel("deepseek-chat"), ListedModel("deepseek-coder", toolCalls = false)))
    private val qwen = Provider("p2", "Qwen (Alibaba Cloud)", ProviderConfig.Kind.OpenAiCompat, "https://dashscope.aliyuncs.com/compatible-mode/v1",
        listOf("qwen-max", "qwen-plus", "qwen-turbo", "qwen-vl-max", "qwen-long").map { ListedModel(it) })
    private val main = ProviderConfig("c1", deepseek.kind, deepseek.baseUrl, "deepseek-chat", caps, deepseek.name, deepseek.id)
    private val vision = ProviderConfig("c2", qwen.kind, qwen.baseUrl, "qwen-vl-max", caps, qwen.name, qwen.id)

    private fun connected(roles: RoleChoices = RoleChoices(main = "c1")) = ModelSetupUi(
        form, providers = listOf(deepseek, qwen), configs = listOf(main, vision), roles = roles, keyed = setOf(deepseek.id, qwen.id),
    )

    private fun show(ui: ModelSetupUi, onboarding: Boolean = true) =
        compose.setContent { AiraTheme { ModelSetupContent(ui, onboarding = onboarding, actions = actions, onBack = {}) } }

    @Test fun welcomeStarts() {
        compose.setContent { AiraTheme { WelcomeScreen { calls += "start" } } }
        compose.onNodeWithText(WelcomeCopy.TITLE).assertIsDisplayed()
        compose.onNodeWithTag("welcome-start").performClick()
        assertEquals(listOf("start"), calls)
    }

    @Test fun firstVisitShowsFormAndNextIsDisabled() {
        show(ModelSetupUi(form))
        compose.onNodeWithTag("setup-next").assertIsNotEnabled()
        // A "Sign in with an account" group was added above, so the button may be off screen: scroll to it first, then tap
        compose.onNodeWithTag("setup-test").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("preset-Kimi").performScrollTo().performClick()
        assertEquals(listOf("test", "preset Kimi"), calls)
    }

    /** "Save without testing" asks once first: it explains the consequences, cancelling does nothing, and only confirming saves. */
    @Test fun saveWithoutTestAsksBeforeSaving() {
        show(ModelSetupUi(form))
        compose.onNodeWithTag("setup-save-untested").performScrollTo().performClick()
        compose.onNodeWithText(ModelSetupCopy.SAVE_UNTESTED_TITLE).assertIsDisplayed()
        compose.onNodeWithText(ModelSetupCopy.SAVE_UNTESTED_BODY).assertIsDisplayed()
        // Cancel: nothing is saved
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(calls.isEmpty())
        // Confirm: save
        compose.onNodeWithTag("setup-save-untested").performScrollTo().performClick()
        compose.onNodeWithText(ModelSetupCopy.SAVE_UNTESTED_CONFIRM).performClick()
        assertEquals(listOf("save untested"), calls)
    }

    @Test fun connectedProvidersAreListedAndNextEnables() {
        show(connected())
        compose.onNodeWithTag("context-main").assertDoesNotExist()
        // The provider group no longer has a small heading (b8d40cd4), look straight at one row per provider
        compose.onNodeWithTag("provider-DeepSeek").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Connected · 2 models · used as Main model, Light model").performScrollTo().assertIsDisplayed()
        // The light card also shows the main model name under "Use the main model", so only look inside the main model card
        compose.onNodeWithTag("role-main").performScrollTo().assertTextContains("deepseek-chat", substring = true)
        // The form collapses, leaving one entry point
        compose.onNodeWithTag("setup-test").assertDoesNotExist()
        compose.onNodeWithText(ModelsCopy.ADD_PROVIDER).performScrollTo().performClick()
        compose.onNodeWithTag("provider-Qwen (Alibaba Cloud)").performScrollTo().performClick()
        compose.onNodeWithTag("role-vision").performScrollTo().performClick()
        compose.onNodeWithTag("setup-next").assertIsEnabled().performClick()
        assertEquals(listOf("open form", "provider p2", "role Vision", "next"), calls)
    }

    @Test fun settingsPageShowsAllThreeRolesWithoutBottomButton() {
        show(connected(RoleChoices(main = "c1", vision = RoleChoice.Off, light = RoleChoice.SameAsMain)), onboarding = false)
        compose.onNodeWithText(ModelsCopy.TITLE).assertIsDisplayed()
        compose.onNodeWithText(ModelsCopy.LEAD).assertDoesNotExist()
        // The change takes effect on the spot, the back button at the top left is enough
        compose.onNodeWithTag("setup-next").assertDoesNotExist()
        ModelRole.entries.forEach { compose.onNodeWithText(ModelsCopy.roleLabel(it)).assertIsDisplayed() }
        compose.onNodeWithText(ModelsCopy.OFF).assertIsDisplayed()
        compose.onNodeWithText(ModelsCopy.OFF_NOTE).assertIsDisplayed()
        compose.onNodeWithText(ModelsCopy.SAME_AS_MAIN).assertIsDisplayed()
        compose.onNodeWithTag("role-light").performClick()
        assertEquals(listOf("role Light"), calls)
    }

    @Test fun settingsShowsSelectedTtsModelInTheSameRoleCardStyle() {
        val provider = deepseek
        val ui = connected().copy(providers = listOf(provider, qwen))
        compose.setContent {
            AiraTheme {
                ModelSetupContent(
                    ui, onboarding = false, actions = ModelSetupActions(openVoice = { calls += "voice" }),
                    voiceChoice = VoiceChoice(provider.id, "tts-a", TtsProtocol.OpenAiSpeech), onBack = {},
                )
            }
        }
        compose.onNodeWithTag("role-voice").performScrollTo()
            .assertTextContains("tts-a").assertTextContains("DeepSeek").performClick()
        assertEquals(listOf("voice"), calls)
    }

    @Test fun liveMigratedCatalogShowsVoiceGroupWithoutViewModelCatalog() {
        // The settings page's vm has no voice controller (sttCatalog is empty), so it decides about migration only from the catalog the page collected
        val snapshot = com.ganguydhrubo.aira.voice.model.VoiceCatalogSnapshot(
            services = listOf(com.ganguydhrubo.aira.voice.model.SttSelectionController.SYSTEM_STT_SERVICE),
            models = listOf(com.ganguydhrubo.aira.voice.model.SttSelectionController.SYSTEM_STT_MODEL),
            legacyMigrationComplete = true,
        )
        compose.setContent {
            AiraTheme {
                ModelSetupContent(
                    connected(), onboarding = false,
                    actions = ModelSetupActions(
                        openSpeech = {}, openVoice = {}, openCallMode = {}, openVoiceCatalog = {},
                    ),
                    liveVoiceCatalog = snapshot,
                    onBack = {},
                )
            }
        }
        compose.onNodeWithTag("role-voice").assertDoesNotExist()
        compose.onNodeWithTag("voice-hub-call-mode").performScrollTo().assertExists()
    }

    @Test fun migratedCatalogShowsOneVoiceGroupWithThreeUses() {
        val snapshot = com.ganguydhrubo.aira.voice.model.VoiceCatalogSnapshot(
            services = listOf(com.ganguydhrubo.aira.voice.model.SttSelectionController.SYSTEM_STT_SERVICE),
            models = listOf(com.ganguydhrubo.aira.voice.model.SttSelectionController.SYSTEM_STT_MODEL),
            legacyMigrationComplete = true,
        )
        val ui = connected().copy(sttCatalog = snapshot)
        compose.setContent {
            AiraTheme {
                ModelSetupContent(
                    ui, onboarding = false,
                    actions = ModelSetupActions(
                        openSpeech = { calls += "stt" }, openVoice = { calls += "tts" },
                        openCallMode = { calls += "callMode" }, openVoiceCatalog = { calls += "services" },
                    ),
                    onBack = {},
                )
            }
        }
        compose.onNodeWithTag("role-voice").assertDoesNotExist()
        compose.onNodeWithTag("voice-hub-stt").performScrollTo().performClick()
        compose.onNodeWithTag("voice-hub-tts").performScrollTo().performClick()
        compose.onNodeWithTag("voice-hub-call-mode").performScrollTo().performClick()
        compose.onNodeWithTag("voice-hub-services").performScrollTo().performClick()
        assertEquals(listOf("stt", "tts", "callMode", "services"), calls)
    }

    @Test fun voiceSettingsShowsSavedChoiceWithoutModelList() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "voice-inline-${tmp.root.name}"
        val prefs = context.getSharedPreferences(prefsName, android.content.Context.MODE_PRIVATE)
        val settings = VoiceSettings(prefs)
        val store = navStore()
        val p = store.connect("Mixed", deepseek.kind, "https://mixed.test/v1", null,
            listOf(ListedModel("speech-a"), ListedModel("speech-b"), ListedModel("chat-only")))
        val choice = VoiceChoice(p.id, "speech-a", TtsProtocol.OpenAiSpeech, "voice-a", speed = 1.25f)
        settings.setChoice(choice)
        var backs = 0
        try {
            compose.setContent { AiraTheme { VoiceModelContent(store, settings) { backs++ } } }
            compose.onNodeWithText("voice-a").performScrollTo().assertIsDisplayed()
            assertEquals(0, backs)
            compose.onNodeWithContentDescription("Back").performClick()
            assertEquals(1, backs)
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test fun settingsPageOpensTokenUsageButOnboardingDoesNotShowIt() {
        // A test can only call setContent once: the same content switches between onboarding / settings
        var onboarding by mutableStateOf(false)
        compose.setContent { AiraTheme { ModelSetupContent(connected(), onboarding = onboarding, actions = actions, onBack = {}) } }
        compose.onNodeWithText(UsageCopy.TITLE).performScrollTo().performClick()
        assertEquals(listOf("usage"), calls)
        onboarding = true
        compose.waitForIdle()
        compose.onNodeWithText(UsageCopy.TITLE).assertDoesNotExist()
    }

    @Test fun decisionModelHasAnIndependentSettingsEntry() {
        show(connected(), onboarding = false)
        compose.onNodeWithText("Decision model").performScrollTo().performClick()
        assertEquals(listOf("decision"), calls)
    }

    @Test fun decisionModelIsNotAnOnboardingRequirement() {
        show(connected(), onboarding = true)
        compose.onNodeWithText("Decision model").assertDoesNotExist()
        compose.onNodeWithTag("setup-next").assertIsEnabled()
    }

    private fun navStore() = ProviderStore(tmp.root, AesGcmKeyCipher { error("No key in this fixture") },
        modelLister = { _, _, _, _ -> error("Navigation must not query the fixture provider") },
        modelFactory = { _, _, _, _ -> error("Navigation must not run inference") },
    )

    private fun openFormAndGoBack(pickerTitle: String) {
        compose.awaitOne(ModelsCopy.ADD_PROVIDER).performScrollTo().performClick()
        compose.onNodeWithTag("setup-test").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.awaitOne(pickerTitle).assertIsDisplayed()
        compose.onNodeWithTag("setup-test").assertDoesNotExist()
    }

    @Test fun addProviderReturnsToEachRole() {
        val store = navStore()
        val id = "local-model"
        val p = store.connect("Local", deepseek.kind, "https://local.test/v1", null, listOf(ListedModel(id)))
        assertTrue(store.use(ModelRole.Main, p.id, id, caps))
        compose.setContent { AiraTheme { ModelSetupScreen(store, onboarding = false, onBack = {}, onDone = {}) } }
        for (role in ModelRole.entries) {
            compose.onNodeWithTag("role-${role.name.lowercase()}").performScrollTo().performClick()
            openFormAndGoBack(ModelsCopy.roleName(role))
            compose.onNodeWithContentDescription("Back").performClick()
        }
    }

    @Test fun addingProviderFromFallbackReturnsToItsRoleAndSlot() {
        val store = navStore()
        val id = "local-model"
        val p = store.connect("Local", deepseek.kind, "https://local.test/v1", null, listOf(ListedModel(id)))
        for (role in ModelRole.entries) assertTrue(store.use(role, p.id, id, caps))
        compose.setContent { AiraTheme { ModelSetupScreen(store, onboarding = false, onBack = {}, onDone = {}) } }
        for (role in ModelRole.entries) {
            compose.onNodeWithText("${ModelsCopy.roleName(role)} Failover Chain").performScrollTo().performClick()
            compose.onNodeWithTag("role-fallback-${role.name.lowercase()}-0").performScrollTo().performClick()
            openFormAndGoBack(ModelsCopy.fallbackLabel(role, 0))
            compose.onNodeWithContentDescription("Back").performClick()
        }
    }

    @Test fun contextFormValidatesPreviewsAndSavesTheModelUsedForNewTasks() {
        val store = ProviderStore(tmp.root, AesGcmKeyCipher { error("Fixture has no API key") })
        val provider = store.connect("Test", deepseek.kind, "https://example.test/v1", null, listOf(ListedModel("m")))
        store.use(ModelRole.Main, provider.id, "m", caps.copy(contextTokens = 32_000))
        compose.setContent { AiraTheme { ModelSetupScreen(store, onboarding = false, onBack = {}, onDone = {}) } }
        val open = compose.onNodeWithTag("context-main")
        val window = compose.onNodeWithTag("context-window")
        val trigger = compose.onNodeWithTag("context-trigger")
        val readTimeout = compose.onNodeWithTag("context-read-timeout")
        val save = compose.onNodeWithTag("context-save")
        val preview = compose.onNodeWithTag("context-effective")
        compose.onNodeWithTag("context-light").assertDoesNotExist()
        open.performScrollTo().performClick()
        preview.assertTextContains("18000", substring = true)
        for (invalid in listOf("0", "-1", "1e6", "2147483648")) {
            window.performTextReplacement(invalid)
            save.assertIsNotEnabled()
        }
        window.performTextReplacement("1000000")
        preview.assertTextContains("967000", substring = true)
        for (invalid in listOf("499999", "980001", "+600000")) {
            trigger.performTextReplacement(invalid)
            save.assertIsNotEnabled()
        }
        trigger.performTextReplacement("600000")
        for (invalid in listOf("0", "-1", "1e6", "2147484", "2147483648")) {
            readTimeout.performTextReplacement(invalid)
            save.assertIsNotEnabled()
        }
        readTimeout.performTextReplacement("600")
        save.assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1_000_000, store.modelFor(ModelRole.Main)!!.capabilities.contextTokens)
            assertEquals(600_000, store.modelFor(ModelRole.Light)!!.capabilities.compactionTriggerTokens)
        }
        open.performScrollTo().performClick()
        trigger.assertTextContains("600000")
        readTimeout.assertTextContains("600")
        compose.onNodeWithText("Reset").performScrollTo().performClick()
        preview.assertTextContains("18000", substring = true)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(ModelContextSettings(1_000_000, 600_000, 600), store.provider(provider.id)!!.contextSettings["m"])
        open.performScrollTo().performClick()
        compose.onNodeWithText("Reset").performScrollTo().performClick()
        save.performClick()
        compose.runOnIdle { assertEquals(null, store.provider(provider.id)!!.contextSettings["m"]) }
    }

    @Test fun visionPickerOffersSameAsMainAndOffAndListsEveryModel() {
        val picked = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                RolePickerContent(
                    connected(RoleChoices(main = "c1", vision = RoleChoice.Off)), ModelRole.Vision,
                    RolePickerActions(pick = { p, m -> picked += "$p $m" }, choose = { picked += "$it" }),
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText(ModelsCopy.VISION_SAME_NOTE).assertIsDisplayed()
        compose.onNodeWithText(ModelsCopy.SAME_AS_MAIN).performClick()
        compose.onNodeWithText(ModelsCopy.OFF).performClick()
        compose.onNodeWithText("DeepSeek").assertIsDisplayed()
        // Not greyed out by capability
        compose.onNodeWithText("deepseek-coder").assertIsEnabled().performClick()
        compose.onNodeWithText("qwen-long").performScrollTo().performClick()
        assertEquals(listOf("${RoleChoice.SameAsMain}", "${RoleChoice.Off}", "p1 deepseek-coder", "p2 qwen-long"), picked)
    }

    @Test fun chatPickerShowsAllModelsRegardlessOfTtsMarks() {
        val mixed = deepseek.copy(
            models = deepseek.models.orEmpty() + ListedModel("speech-mixed"),
            ttsModels = setOf("speech-mixed"),
        )
        val speechOnly = deepseek.copy(
            id = "speech-only",
            name = "Local Voice",
            models = listOf(ListedModel("fishaudio/drama-3-int4")),
            ttsModels = setOf("fishaudio/drama-3-int4"),
        )
        val ui = connected().copy(providers = listOf(mixed, speechOnly))
        compose.setContent {
            AiraTheme {
                RolePickerContent(ui, ModelRole.Main, RolePickerActions(), onBack = {})
            }
        }
        compose.onNodeWithText("DeepSeek").assertIsDisplayed()
        compose.onNodeWithText("deepseek-chat").assertIsDisplayed()
        // Models and providers are no longer hidden by ttsModels
        compose.onNodeWithText("speech-mixed").assertIsDisplayed()
        compose.onNodeWithText("Local Voice").assertIsDisplayed()
        compose.onNodeWithText("fishaudio/drama-3-int4").assertIsDisplayed()
    }

    @Test fun lightPickerOffersOnlySameAsMain() {
        compose.setContent { AiraTheme { RolePickerContent(connected(), ModelRole.Light, RolePickerActions(), onBack = {}) } }
        compose.onNodeWithText(ModelsCopy.LIGHT_SAME_NOTE).assertIsDisplayed()
        compose.onNodeWithText(ModelsCopy.OFF).assertDoesNotExist()
        compose.onNodeWithText(ModelsCopy.roleHint(ModelRole.Light)).assertIsDisplayed()
    }

    @Test fun pickerFiltersWhenThereAreManyModels() {
        val many = qwen.copy(models = (1..9).map { ListedModel("qwen-$it") })
        val ui = ModelSetupUi(form, providers = listOf(deepseek, many), configs = listOf(main), roles = RoleChoices(main = "c1"))
        compose.setContent { AiraTheme { RolePickerContent(ui, ModelRole.Main, RolePickerActions(), onBack = {}) } }
        compose.onNodeWithTag("model-filter").performTextInput("qwen-9")
        // The filter box also contains these words, so only look at the row that is not the input box
        compose.onNode(hasText("qwen-9") and !hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithText("qwen-1").assertDoesNotExist()
        compose.onNodeWithText("DeepSeek").assertDoesNotExist()
    }

    @Test fun providerDetailPreviewsInUseModelsFirstAndLinksToAll() {
        val got = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                ProviderDetailContent(
                    connected(RoleChoices(main = "c1", vision = RoleChoice.Model("c2")))
                        .copy(providerKeyMap = mapOf(qwen.id to listOf("sk-qwen-0123456789"))),
                    qwen, ProviderDetailActions(showAll = { got += "all" }), onBack = {},
                )
            }
        }
        compose.onNodeWithText(ModelsCopy.CONNECTED).assertIsDisplayed()
        // Keys are listed one by one in the "API Key" card, with the middle hidden by default
        compose.onNodeWithText("sk-qwen-…6789").performScrollTo().assertIsDisplayed()
        // The ones in use come first, only 3 are shown; the Key card and usage card are above, so scroll to the model first
        compose.onNodeWithTag("model-qwen-vl-max").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(ModelsCopy.roleName(ModelRole.Vision)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("model-qwen-max").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("model-qwen-plus").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("model-qwen-turbo").assertDoesNotExist()
        compose.onNodeWithText(ModelsCopy.viewAll(5)).performScrollTo().performClick()
        assertEquals(listOf("all"), got)
        // Before deleting, it says clearly which purpose is affected
        compose.onNodeWithText(ModelsCopy.DELETE).performScrollTo().performClick()
        compose.awaitOne(ModelsCopy.deleteBody(listOf(ModelRole.Vision)), inDialog = true).assertIsDisplayed()
    }

    @Test fun providerRetestConfirmsOneNamedModelBeforeCallingIt() {
        val provider = deepseek.copy(models = emptyList())
        val second = main.copy(id = "c3", model = "deepseek-other")
        val ui = connected(RoleChoices(main = main.id, light = RoleChoice.Model(second.id))).copy(
            providers = listOf(provider, qwen), configs = listOf(main, second),
        )
        val tested = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                ProviderDetailContent(ui, provider, ProviderDetailActions(retestModel = { tested += it }), onBack = {})
            }
        }
        val model = main.model
        val action = compose.onNodeWithTag("provider-retest-$model").performScrollTo()
        action.performClick()
        compose.awaitOne(appString(R.string.models_retest_confirm_title), inDialog = true).assertIsDisplayed()
        compose.onNode(hasText(model, substring = true) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        assertTrue(tested.isEmpty())
        compose.awaitOne(ModelSetupCopy.CANCEL, inDialog = true).performClick()
        assertTrue(tested.isEmpty())
        action.performClick()
        compose.onNodeWithTag("provider-confirm-retest").performClick()
        assertEquals(listOf(model), tested)
    }

    @Test fun tappingAModelOpensUseAsSheetAndAssigns() {
        val used = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                ProviderDetailContent(connected(), deepseek, ProviderDetailActions(use = { role, m, done -> used.add("$role $m"); done() }), onBack = {})
            }
        }
        compose.onNodeWithTag("model-deepseek-coder").performClick()
        compose.awaitOne(ModelsCopy.useAsSubtitle("DeepSeek")).assertIsDisplayed()
        compose.awaitOne(ModelsCopy.roleName(ModelRole.Vision)).performClick()
        compose.waitForIdle()
        assertEquals(listOf("Vision deepseek-coder"), used)
    }

    @Test fun useAsSheetMarksTheCurrentRole() {
        compose.setContent { AiraTheme { ProviderDetailContent(connected(), deepseek, ProviderDetailActions(), onBack = {}) } }
        compose.onNodeWithTag("model-deepseek-chat").performClick()
        compose.awaitOne(ModelsCopy.IN_USE).assertIsDisplayed()
        compose.awaitOne(ModelSetupCopy.CANCEL).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(ModelsCopy.IN_USE).assertDoesNotExist()
    }

    @Test fun openAiModelSheetSavesTheSelectedSpeedForThatModel() {
        val model = "gpt-test"
        var provider by mutableStateOf(Provider(
            "openai", "OpenAI", ProviderConfig.Kind.OpenAiResponses, "https://api.openai.com/v1",
            models = listOf(ListedModel(model)),
        ))
        compose.setContent {
            AiraTheme {
                ProviderDetailContent(
                    ModelSetupUi(form, providers = listOf(provider)), provider,
                    ProviderDetailActions(setServiceTier = { modelId, tier ->
                        if (modelId != model || tier == null) false else {
                            provider = provider.copy(serviceTiers = mapOf(modelId to tier))
                            true
                        }
                    }),
                    onBack = {},
                )
            }
        }
        compose.onNodeWithTag("model-$model").performScrollTo().performClick()
        compose.onNodeWithTag("model-response-speed").performScrollTo().performClick()
        compose.awaitOne("Ultrafast", inDialog = true).performClick()
        compose.runOnIdle { assertEquals(OpenAiServiceTier.Ultrafast, provider.serviceTiers[model]) }
        compose.onNodeWithTag("model-response-speed").assertTextContains("Ultrafast")
    }

    @Test fun allModelsSearchesAndRefreshes() {
        val got = mutableListOf<String>()
        compose.setContent {
            AiraTheme {
                AllModelsContent(
                    connected(RoleChoices(main = "c1", vision = RoleChoice.Model("c2"))), qwen,
                    ProviderDetailActions(refresh = { got += "refresh" }), onBack = {},
                )
            }
        }
        compose.onNodeWithText(ModelsCopy.allModelsTitle("Qwen (Alibaba Cloud)")).assertIsDisplayed()
        compose.onNodeWithTag("model-qwen-long").assertIsDisplayed()
        compose.onNodeWithTag("all-models-filter").performTextInput("plus")
        compose.onNodeWithTag("model-qwen-plus").assertIsDisplayed()
        compose.onNodeWithTag("model-qwen-long").assertDoesNotExist()
        compose.onNodeWithContentDescription(ModelsCopy.REFRESH).performClick()
        assertEquals(listOf("refresh"), got)
    }

    @Test fun allModelsShowsRefreshInProgress() {
        val running = connected().copy(listing = mapOf(qwen.id to ListState.Running))
        compose.setContent { AiraTheme { AllModelsContent(running, qwen, ProviderDetailActions(), onBack = {}) } }
        compose.onNodeWithText(ModelsCopy.LISTING).assertIsDisplayed()
        compose.onNodeWithContentDescription(ModelsCopy.REFRESH).assertIsNotEnabled()
    }

    // ---------- Sign in with an account ----------

    private val grok = Provider("p3", "xAI / Grok", ProviderConfig.Kind.Xai, "https://api.x.ai/v1", listOf(ListedModel("grok-4"), ListedModel("grok-4-fast")))

    @Test fun addFormListsAccountSignInsAboveApiKeys() {
        show(ModelSetupUi(form))
        compose.onNodeWithText(ModelsCopy.SIGN_IN_GROUP).assertIsDisplayed()
        compose.onNodeWithText(ModelsCopy.KEY_GROUP).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("signin-chatgpt").performScrollTo().performClick()
        compose.onNodeWithTag("signin-xai").performScrollTo().performClick()
        compose.onNodeWithTag("signin-openrouter").performScrollTo().performClick()
        assertEquals(listOf("signin ChatGpt", "signin Xai", "signin OpenRouter"), calls)
    }

    @Test fun signedInAccountRowOpensTheProvider() {
        // When a provider already exists, "Add provider" is a separate sub-page (see ModelSubPage.AddProvider in ModelSetupScreen), rendered the way it looks
        val ui = ModelSetupUi(form, formOpen = true, providers = listOf(grok), xaiAccount = SubscriptionAccount("me@example.com", signedIn = true))
        compose.setContent { AiraTheme { Page(ModelsCopy.ADD_PROVIDER, onBack = {}) { AddProviderForm(ui, actions, standalone = true) } } }
        compose.onNodeWithTag("signin-xai-signed-in", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("signin-openrouter-signed-in", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("signin-xai").performScrollTo().performClick()
        assertEquals(listOf("provider p3"), calls)
    }

    @Test fun xaiSheetWarnsFirstThenShowsTheCode() {
        val started = mutableListOf<String>()
        val actions = SignInSheetActions(start = { started += "start $it" }, cancel = { started += "cancel $it" }, useApiKey = { started += "key $it" })
        var ui by mutableStateOf(ModelSetupUi(form))
        compose.setContent { AiraTheme { SignInSheetBody(ui, SignInKind.Xai, actions) } }
        compose.onNodeWithText(ModelsCopy.signInTitle(SignInKind.Xai)).assertIsDisplayed()
        compose.onNodeWithTag("signin-risk").assertIsDisplayed()
        compose.onNodeWithTag("signin-start").performClick()
        compose.onNodeWithTag("signin-use-key").performClick()
        ui = ui.copy(accountSignIn = AccountSignInUi(AccountProvider.Xai, running = true, userCode = "KQ7M-P2XD", openUrl = "https://accounts.x.ai/device",
            expiresAtMs = System.currentTimeMillis() + 600_000))
        compose.onNodeWithTag("signin-code").assertTextContains("KQ7M-P2XD")
        compose.onNodeWithText(ModelsCopy.XAI_CODE_COPY_REOPEN).assertIsDisplayed()
        compose.onNodeWithTag("signin-cancel").performClick()
        assertEquals(listOf("start Xai", "key Xai", "cancel Xai"), started)
    }

    @Test fun openRouterSheetShowsFailureAndCanRetry() {
        val started = mutableListOf<String>()
        val ui = ModelSetupUi(form, accountSignIn = AccountSignInUi(AccountProvider.OpenRouter, failure = "Sign-in was cancelled."))
        compose.setContent { AiraTheme { SignInSheetBody(ui, SignInKind.OpenRouter, SignInSheetActions(start = { started += "$it" })) } }
        compose.onNodeWithText(ModelsCopy.signInStart(SignInKind.OpenRouter)).assertIsDisplayed()
        compose.onNodeWithTag("signin-risk").assertDoesNotExist()
        compose.onNodeWithTag("signin-failed").assertTextContains("Sign-in was cancelled.")
        compose.onNodeWithTag("signin-start").performClick()
        assertEquals(listOf("OpenRouter"), started)
    }

    @Test fun signedInXaiDetailShowsAccountSetMainAndThe403Note() {
        val got = mutableListOf<String>()
        val ui = ModelSetupUi(form, providers = listOf(deepseek, grok), configs = listOf(main), roles = RoleChoices(main = "c1"),
            xaiAccount = SubscriptionAccount("me@example.com", signedIn = true))
        compose.setContent {
            AiraTheme {
                ProviderDetailContent(ui, grok, ProviderDetailActions(useAsMain = { got += "main" }, signOut = { got += "out" }), onBack = {})
            }
        }
        compose.onNodeWithText("me@example.com").assertIsDisplayed()
        compose.onNodeWithTag("account-403-note").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(ModelsCopy.SET_MAIN).performScrollTo().performClick()
        compose.onNodeWithText(ModelsCopy.CHATGPT_SIGN_OUT).performScrollTo().performClick()
        assertEquals(listOf("main", "out"), got)
    }
}
