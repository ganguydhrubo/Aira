package com.ganguydhrubo.aira.ui

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.core.assembly.legacyNames
import com.ganguydhrubo.aira.core.tool.LegacyNames
import com.ganguydhrubo.aira.core.tool.ToolIndex

/**
 * How a tool is described in the UI: the label declared by the tool (English) is replaced by the matching resource for the UI language; a tool without a label shows its tool name as is.
 * Old names in run records from before a rename are recognized as the current tool through [legacy].
 */
class ToolLabels(private val tools: ToolIndex, private val legacy: LegacyNames = legacyNames()) {
    fun label(tool: String): String {
        // A tool without a declared label falls back to a lookup by tool name (still showing the tool name when none is found), and a declared one is looked up by its declared text as before.
        val declared = (tools[tool] ?: legacy.resolve(tool)?.let { tools[it] })?.label ?: tool
        return TOOL_LABELS[declared]?.let { tr(it) } ?: declared
    }

    companion object {
        /** The label declared by the tool to UI text; the English resource matches the label exactly (ToolLabelsTest checks that every tool has one). */
        val TOOL_LABELS: Map<String, Int> = mapOf(
            "SMS login" to R.string.sms_login_tool,
            "List installed apps" to R.string.tool_list_apps,
            "Open app" to R.string.tool_open_app,
            "Share text to app" to R.string.tool_share_text,
            "Share audio to app" to R.string.tool_share_audio,
            "Share image to app" to R.string.tool_share_image,
            "Generate speech" to R.string.tool_audio_generate,
            "Save audio" to R.string.tool_audio_save,
            "Transcribe audio" to R.string.tool_audio_transcribe,
            "Speak" to R.string.tool_speak,
            "Share video to app" to R.string.tool_share_video,
            "Generate video" to R.string.tool_video_generate,
            "Watch video" to R.string.tool_video_frames,
            "View video info" to R.string.tool_video_info,
            "Save video" to R.string.tool_video_save,
            "Set alarm" to R.string.tool_set_alarm,
            "Set timer" to R.string.tool_set_timer,
            "View alarms" to R.string.tool_show_alarms,
            "Add event" to R.string.tool_add_calendar_event,
            "Add events in bulk" to R.string.tool_calendar_bulk_insert,
            "Turn picker wheel" to R.string.tool_set_wheel,
            "Scroll to find" to R.string.tool_scroll_find,
            "Wait for UI condition" to R.string.tool_wait_condition,
            "Wait for UI event" to R.string.tool_wait_event,
            "Extract UI data" to R.string.tool_extract,
            "Check popup" to R.string.tool_check_dialog,
            "Multi-touch gesture" to R.string.tool_gesture,
            "System command" to R.string.tool_shell,
            "Root command" to R.string.tool_root,
            "Call status" to R.string.calls_tool_state,
            "Place a call" to R.string.calls_tool_dial,
            "AI answers" to R.string.calls_answer,
            "Hang up" to R.string.calls_tool_hangup,
            "Manual takeover" to R.string.calls_takeover,
            "Find UI controls" to R.string.tool_find_element,
            "Collect multi-screen content" to R.string.tool_collect,
            "Several phone actions" to R.string.tool_phone_run,
            "Browse device files" to R.string.tool_list_device_files,
            "Search device files" to R.string.tool_search_device_files,
            "Copy device file" to R.string.tool_copy_device_file,
            "Handle files" to R.string.tool_process_files,
            "Run bundled script" to R.string.tool_run_script,
            "Read file" to R.string.tool_read_file,
            "View image" to R.string.tool_view_image,
            "Write file" to R.string.tool_write_file,
            "Search files" to R.string.tool_search_files,
            "Export file" to R.string.tool_export_file,
            "View authorised folders" to R.string.tool_list_folder_files,
            "Generate image" to R.string.tool_image_generate,
            "Edit image" to R.string.tool_image_edit,
            "Save image" to R.string.tool_image_save,
            "Open web page" to R.string.tool_open_page,
            "Search the web" to R.string.web_search_action,
            "Switch web tab" to R.string.tool_switch_tab,
            "Switch web version" to R.string.tool_switch_version,
            "Keep page open" to R.string.tool_keep_page,
            "Set whether an app stays or closes after the task" to R.string.tool_app_after_task,
            "Read web page" to R.string.tool_read_page,
            "View downloads" to R.string.tool_downloads,
            "View data received by the page" to R.string.tool_network,
            "Wait for page change" to R.string.tool_wait_page,
            "Read web data" to R.string.tool_read_script,
            "Run site command" to R.string.tool_site_command,
            "Upload file" to R.string.tool_upload,
            "Hit an obstacle" to R.string.tool_obstacle,
            "Look up app/site knowledge" to R.string.tool_find_knowledge,
            "Look up skills" to R.string.tool_find_skill,
            "Read app/site knowledge" to R.string.tool_read_knowledge,
            "Read skill" to R.string.tool_read_skill,
            "Save skill" to R.string.tool_save_skill,
            "Search memory" to R.string.tool_memory_search,
            "Write to memory" to R.string.tool_memory_save,
            "Edit memory" to R.string.tool_memory_edit,
            "View settings" to R.string.tool_list_settings,
            "Change setting" to R.string.tool_set_setting,
            "View own state" to R.string.tool_aira_status,
            "Open an Aira page" to R.string.tool_aira_open_screen,
            "Open file" to R.string.tool_aira_open_file,
            "Send notification" to R.string.tool_aira_notify,
            "Copy text" to R.string.tool_aira_copy,
            "Open in browser" to R.string.tool_aira_open_in_browser,
            "Search in browser" to R.string.tool_aira_search_in_browser,
            "View website sign-ins" to R.string.tool_aira_sites,
            "View the page being viewed" to R.string.tool_aira_user_page,
            "Ask you to sign in to a website" to R.string.tool_aira_login_site,
            "Check sign-in" to R.string.tool_aira_confirm_login,
            "Favorite sites" to R.string.tool_aira_favorites,
            "Explain why it didn’t work" to R.string.tool_explain_failure,
            "Ask you a question" to R.string.tool_ask_user,
            "Ask you to take over" to R.string.tool_takeover,
            "Ask for your OK" to R.string.tool_confirm,
            "Wait" to R.string.tool_wait,
            "Check the screen" to R.string.tool_diagnose,
            "Back" to R.string.tool_back,
            "Press key" to R.string.tool_press_key,
            "Look at the screen" to R.string.tool_observe,
            "Read UI elements" to R.string.tool_list_elements,
            "Screenshot" to R.string.tool_screenshot,
            "Scroll" to R.string.tool_scroll,
            "Swipe" to R.string.tool_swipe,
            "Tap" to R.string.tool_tap,
            "Type text" to R.string.tool_type,
            "Clear input field" to R.string.tool_clear,
        )
    }
}
