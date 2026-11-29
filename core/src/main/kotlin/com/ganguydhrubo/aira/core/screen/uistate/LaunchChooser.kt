package com.ganguydhrubo.aira.core.screen.uistate

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One item listed when the system asks "which one to open". [clone]: whether it is the one under another user (clone, work profile); null if it cannot be told. */
data class ChoiceOption(val label: String, val clone: Boolean?)

/** The "which one to open" window the system pops up after opening an app: [packageName] is the package of the asking window, [options] are the options that mention this app. */
data class LaunchChoice(val packageName: String, val options: List<ChoiceOption>) {
    fun toJson(): JsonObject = buildJsonObject {
        put("package", packageName)
        put("options", buildJsonArray {
            for (o in options) add(buildJsonObject { put("label", o.label); o.clone?.let { put("clone", it) } })
        })
    }
}

/**
 * Recognise "which one to open": after opening an app, a window of another system package is now on top, and the options in the window mention this app's name.
 * When the same app is installed under two users (clone, work profile), some systems first ask which copy to use; if not recognised it is taken as not opened, and the model reopens and gets asked again and again.
 */
object LaunchChooser {
    /**
     * The tappable options in the window elements that mention the app name [appLabel]; null if there are none (it is not asking which one to open). Only tappable ones are recognised:
     * explanatory text such as a permission dialog may also mention the app name, but its buttons do not carry the app name.
     * [profiles] are the names of the other users on this phone: an option carrying one of them is the other copy, and one whose name is exactly the app name is the original.
     */
    fun options(appLabel: String, elements: List<UiElement>, profiles: List<String>): List<ChoiceOption>? {
        val label = key(appLabel)
        val picked = optionIndices(appLabel, elements)?.map { elements[it] } ?: return null
        val others = profiles.map(::key).filter { it.isNotEmpty() }
        val counts = picked.groupingBy { key(it.name) }.eachCount()
        return picked.map { e ->
            val name = key(e.name)
            val clone = when {
                others.any { name.contains(it) } -> true
                // Two items have exactly the same name (told apart only by a badge): text alone cannot tell which is the original
                counts.getValue(name) > 1 -> null
                name == label -> false
                else -> null
            }
            ChoiceOption(e.name.replace('\n', ' ').trim(), clone)
        }
    }

    /** The indexes in [elements] of the options recognised by [options] (order unchanged); null when it is not asking which one to open. Used when tapping an option. */
    fun optionIndices(appLabel: String, elements: List<UiElement>): List<Int>? {
        val label = key(appLabel)
        if (label.isEmpty()) return null
        return elements.indices.filter { elements[it].let { e -> e.clickable && e.name.isNotBlank() && key(e.name).contains(label) } }.ifEmpty { null }
    }

    private fun key(s: String) = s.filterNot(Char::isWhitespace).lowercase()
}

/** One user of this phone (a line of `pm list users`): [id] the user id, [name] the name (such as clone, work profile), [running] is running. */
data class UserProfile(val id: Int, val name: String, val running: Boolean)

/** Read the output of `pm list users` and `pm list packages`. */
object AppProfiles {
    private val USER = Regex("""UserInfo\{(\d+):(.*):[0-9a-fA-F]+\}(\s+running)?""")
    private val PACKAGE = Regex("""^package:([A-Za-z0-9_.]+)\s*$""")

    fun parseUsers(output: String): List<UserProfile> = output.lineSequence().mapNotNull { line ->
        val m = USER.find(line) ?: return@mapNotNull null
        UserProfile(m.groupValues[1].toInt(), m.groupValues[2].trim(), m.groupValues[3].isNotEmpty())
    }.toList()

    fun parsePackages(output: String): Set<String> =
        output.lineSequence().mapNotNull { PACKAGE.find(it.trim())?.groupValues?.get(1) }.toSet()

    /** In which other users each package is also installed: [others] is user -> the packages installed under that user. */
    fun alsoIn(others: Map<UserProfile, Set<String>>): Map<String, List<String>> {
        val out = linkedMapOf<String, MutableList<String>>()
        for ((user, packages) in others) for (p in packages) out.getOrPut(p) { mutableListOf() } += user.name.ifEmpty { "user ${user.id}" }
        return out
    }
}
