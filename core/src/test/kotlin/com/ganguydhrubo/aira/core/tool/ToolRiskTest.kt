package com.ganguydhrubo.aira.core.tool

import com.ganguydhrubo.aira.core.safety.gate.gateTargetOf
import com.ganguydhrubo.aira.core.safety.gate.GateTarget
import com.ganguydhrubo.aira.core.calls.PhoneCallPort
import com.ganguydhrubo.aira.core.calls.PhoneCallTask
import com.ganguydhrubo.aira.core.model.Part
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import com.ganguydhrubo.aira.core.testing.WEB_SCRIPT_TOOL
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.assembly.allTools
import com.ganguydhrubo.aira.core.cap.audio.AudioPort
import com.ganguydhrubo.aira.core.cap.image.ImagePort
import com.ganguydhrubo.aira.core.cap.image.SavedImage
import com.ganguydhrubo.aira.core.cap.image.StoredImage
import com.ganguydhrubo.aira.core.cap.transcribe.TranscribePort
import com.ganguydhrubo.aira.core.cap.transcribe.Transcript
import com.ganguydhrubo.aira.core.model.GeneratedImage
import com.ganguydhrubo.aira.core.model.ImageCapabilities
import com.ganguydhrubo.aira.core.model.ImageReference
import com.ganguydhrubo.aira.core.model.ImageRequest
import com.ganguydhrubo.aira.core.model.ImageResponse
import com.ganguydhrubo.aira.core.model.SavedAudio
import com.ganguydhrubo.aira.core.model.StoredAudio
import com.ganguydhrubo.aira.core.model.TtsCapabilities
import com.ganguydhrubo.aira.core.model.TtsRequest
import com.ganguydhrubo.aira.core.model.TtsResponse
import com.ganguydhrubo.aira.core.testing.SANDBOX_TOOLS
import com.ganguydhrubo.aira.core.testing.WEB_TOOLS

/** The classification derived from the risk the tool declares, the same as the table listed by name before it became a declaration; the phone and web screen tools each have one with the same verbs. */
class ToolRiskTest {
    private fun both(vararg verbs: String) = verbs.flatMap { listOf("phone_$it", "web_$it") }.toSet()

    /** The table of tools that used to pass the lock-screen / pause gate. */
    private val oldWriting = both("tap", "scroll", "swipe", "type_text", "clear_text", "back", "press_key", "diagnose") + setOf(
        "phone_launch_app", "phone_share_text", "phone_share_audio", "phone_share_image", "phone_share_video", "phone_gesture", "phone_sms_login", "hand_to_user",
        "phone_set_alarm", "phone_set_timer", "phone_show_alarms", "phone_add_calendar_event", "phone_set_wheel",
        "web_navigate", "web_tabs", "web_upload", "web_interact", "web_site_mode", "phone_open_link", "web_keep_open", "phone_app_after_task",
    )
    private val oldSandbox = setOf("run_command", "run_bundled_script", "read_file", "write_file", "search_files", "share_file", "view_image", "list_folder_files")
    private val oldWeb = setOf(
        "web_navigate", "web_read_page", "web_evaluate_js", "web_run_site_command", "web_tabs", "web_downloads", "web_upload",
        "web_site_mode", "web_script", "web_interact", "web_capture", "web_wait_for", "web_keep_open",
    ) + both("observe", "list_elements", "screenshot", "describe", "find_visually", "tap", "scroll", "swipe",
        "type_text", "clear_text", "back", "press_key", "diagnose").filter { it.startsWith("web_") }
    private val names = allTools().map { it.name }

    @Test fun writingToolsDerivedFromRisk() {
        assertEquals(oldWriting, names.filter { isWritingTool(it, JsonObject(emptyMap())) }.toSet())
    }

    @Test fun groupsMatchOldNameSets() {
        assertEquals(oldSandbox, names.filter(::isSandboxTool).toSet())
        assertEquals(oldSandbox, SANDBOX_TOOLS)
        assertEquals(oldWeb, WEB_TOOLS)
    }

    private object NoVideoPort : com.ganguydhrubo.aira.core.cap.video.VideoPort {
        override suspend fun info(path: String) = com.ganguydhrubo.aira.core.cap.video.VideoInfo(path, null, 0, 0, "video/mp4", 0, false)
        override suspend fun frames(path: String, count: Int) = emptyList<com.ganguydhrubo.aira.core.cap.video.VideoFrame>()
        override suspend fun saveToMovies(path: String, name: String?) = com.ganguydhrubo.aira.core.cap.video.SavedVideo("Movies/Aira/x.mp4", "content://x", 0)
    }

    private object NoVideoGeneration : com.ganguydhrubo.aira.core.cap.video.VideoGenerationPort {
        override val modelName = "test-video"
        override val capabilities = com.ganguydhrubo.aira.core.model.VideoCapabilities()
        override suspend fun generate(
            request: com.ganguydhrubo.aira.core.cap.video.VideoGenerationRequest,
            onStage: suspend (com.ganguydhrubo.aira.core.model.VideoJobStage) -> Unit,
        ) =
            com.ganguydhrubo.aira.core.cap.video.VideoTake("/workspace/out/video/x.mp4", null, 0, 0, null)
    }

    private object NoTranscribePort : TranscribePort {
        override suspend fun transcribe(path: String, language: String?) = Transcript("")
    }

    private object NoAudioPort : AudioPort {
        override val modelName = "test-voice"
        override val capabilities = TtsCapabilities(maxChars = 100, formats = setOf("wav"))
        override suspend fun synthesize(request: TtsRequest) = TtsResponse(ByteArray(0), "audio/wav")
        override suspend fun store(response: TtsResponse, nameHint: String?, text: String) = StoredAudio("/workspace/out/audio/x.wav", 0, "audio/wav")
        override suspend fun saveToMusic(path: String, name: String?) = SavedAudio("Music/Aira/x.wav", "content://x", 0)
        override suspend fun speak(request: TtsRequest) {}
    }

    private object NoImagePort : ImagePort {
        override val modelName = "test-image"
        override val capabilities = ImageCapabilities(supportsEdit = true, maxReferences = 1, maxCount = 1)
        override suspend fun generate(request: ImageRequest) = ImageResponse(emptyList())
        override suspend fun readReference(path: String) = ImageReference(ByteArray(0), "image/png")
        override suspend fun store(image: GeneratedImage, nameHint: String?, prompt: String) = StoredImage("/workspace/out/images/x.png", 0, 0, 0)
        override suspend fun saveToGallery(path: String, name: String?) = SavedImage("Pictures/Aira/x.png", "content://x", 0)
    }

    @Test fun readCallsRefuseWhatTheOldListsRefused() = runTest {
        val refused = oldWriting + oldSandbox + WEB_SCRIPT_TOOL +
            setOf("phone_find", "phone_collect", "phone_dialog", "phone_run", "do_each", "phone_system_command", "phone_calendar_bulk_insert", "schedule_task", "spawn_agent", "settings_set", "root_run_command", "web_search",
                "aira_open_screen", "aira_open_file", "aira_notify", "aira_copy",
                "aira_open_in_browser", "aira_search_in_browser", "aira_login_site", "aira_confirm_login", "aira_favorites",
                "phone_call_state", "phone_call_dial", "phone_call_answer", "phone_call_hangup", "phone_call_takeover",
                "list_device_files", "copy_device_file", "search_device_files", "list_device_directory_hints", "update_device_directory_description",
                "audio_generate", "audio_save", "audio_transcribe", "speak",
                "image_generate", "image_edit", "image_save",
                "video_frames", "video_info", "video_save", "video_generate")
        assertEquals(refused, allTools().filter { !it.readOnly }.map { it.name }.toSet())
        // The root command and call tools are registered only when a port is given: give one of each, and all tools are there
        val d = toolDispatcher(FakeScreen(), audio = NoAudioPort, audioSaveEnabled = true, audioSpeakTool = true, transcribe = NoTranscribePort,
            image = NoImagePort, imageSaveEnabled = true, video = NoVideoPort, videoGeneration = NoVideoGeneration, root = object : com.ganguydhrubo.aira.core.cap.root.RootPort {
            override suspend fun run(command: String, timeoutMs: Long) = com.ganguydhrubo.aira.core.cap.root.RootRun.Unavailable
        }, deviceFiles = object : com.ganguydhrubo.aira.core.cap.devicefiles.DeviceFilesPort {
            override suspend fun search(query: com.ganguydhrubo.aira.core.workspace.DeviceFileSearchQuery): com.ganguydhrubo.aira.core.workspace.DeviceFileSearchResult = error("read call reached device files")
            override suspend fun list(path: String?, cursor: String?, limit: Int): com.ganguydhrubo.aira.core.cap.devicefiles.DeviceFilePage = error("read call reached device files")
            override suspend fun importFile(path: String, workspace: String): com.ganguydhrubo.aira.core.workspace.DeviceFileImport = error("read call reached device files")
        }, phoneCalls = object : PhoneCallPort {
            override suspend fun state() = JsonObject(emptyMap())
            override suspend fun dial(number: String, simId: String?, task: PhoneCallTask?, ownerConversationId: String?) = JsonObject(emptyMap())
            override suspend fun answer(callId: String) = JsonObject(emptyMap())
            override suspend fun hangup(callId: String) = JsonObject(emptyMap())
            override suspend fun takeover() = JsonObject(emptyMap())
        })
        for (name in names) {
            val r = d.executeRead(Part.ToolCall("c", name, "{}")).content
            assertEquals(name, name in refused, r["error"] == JsonPrimitive("not_a_read"))
        }
    }

    @Test fun externalToolsDeclareHowTheirTargetIsJudged() {
        for (t in allTools()) assertEquals(t.name, t.risk == Risk.External, t.gateTarget != null || t.approvalRisk != null)
        assertEquals(both("tap", "type_text", "press_key", "swipe", "scroll") + setOf("web_interact", "web_upload", "schedule_task",
            "aira_open_in_browser", "aira_search_in_browser", "aira_login_site"),
            allTools().filter { it.risk == Risk.External }.map { it.name }.toSet())
    }

    /**
     * The several branches that needlessly needCheck / classify used to split by name are now split by declared target; the judgement of each branch did not change,
     * the name-to-target mapping is the same as before, so the judgement results are the same (specific cases are covered by IrreversibleDetectorTest).
     */
    @Test fun gateTargetsMatchOldNameBranches() {
        val perVerb = mapOf("tap" to GateTarget.Tap, "type_text" to GateTarget.Enter, "press_key" to GateTarget.Key, "swipe" to GateTarget.Swipe, "scroll" to GateTarget.Swipe)
        val old = perVerb.flatMap { (v, g) -> listOf("phone_$v" to g, "web_$v" to g) }.toMap() +
            mapOf("web_upload" to GateTarget.FileControl, "web_interact" to GateTarget.Interact)
        for (t in allTools().map { it.name } + "do_steps" + "unknown") assertEquals(t, old[t], gateTargetOf(t))
    }

    @Test fun everyToolHasAUniqueKnownName() {
        assertEquals(names.size, names.toSet().size)
    }
}
