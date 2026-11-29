package com.ganguydhrubo.aira.core.learn.skills

import com.ganguydhrubo.aira.core.learn.knowledge.GuideInfo

/** The kind of plugin skills; the name is `<plugin-id>/<skill-name>`, read-only, appearing or disappearing as the plugin is enabled/disabled. */
const val PLUGIN_KIND = "plugin"

/** Read-only skills provided by enabled plugins; the implementation is provided by the app layer and reads the current registry. */
interface PluginSkills {
    /** Returns only skills of enabled plugins; kind = [PLUGIN_KIND], name = `<pluginId>/<skillName>`. */
    fun entries(): List<GuideInfo>

    /** Reads the body of a file (SKILL.md or an attachment, without the header); null when unreadable. */
    fun read(info: GuideInfo, file: String): String?
}
