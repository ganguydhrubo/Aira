package com.ganguydhrubo.aira.about

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.i18n.tr
import java.net.URLEncoder

/** All Aira's outside addresses live here: the repo, issues, and the two sources used to check for updates. Change an address in this one place only. */
object AiraLinks {
    const val REPO = "https://github.com/ganguydhrubo/Aira"
    const val REPO_LABEL = "github.com/ganguydhrubo/Aira"
    const val README = "$REPO#readme"
    const val RELEASES = "$REPO/releases"
    const val NEW_ISSUE = "$REPO/issues/new"
    const val LINKEDIN = "https://www.linkedin.com/in/dhrubojyoti-gangopadhyay/"
    const val TELEGRAM = "https://t.me/druboG"
    const val TELEGRAM_HANDLE = "@druboG"
    const val EMAIL = "gangulydhrubo@gmail.com"
    const val MAILTO = "mailto:$EMAIL"
    /** Update checks only ask the GitHub releases page (no login, hourly rate limit). */
    const val LATEST_RELEASE_API = "https://api.github.com/repos/ganguydhrubo/Aira/releases/latest"

    /** Device and version info pre-filled into the issue template when sending feedback. */
    data class Device(
        val manufacturer: String,
        val model: String,
        val androidRelease: String,
        val sdk: Int,
        val versionName: String,
        val build: String,
    )

    /** Pre-filled issue body: three lines (model, Android version, Aira version), with a few blank sections below for the user to write in. */
    fun issueBody(d: Device): String {
        val model = if (d.model.startsWith(d.manufacturer, ignoreCase = true)) d.model else "${d.manufacturer} ${d.model}"
        return buildString {
            append(tr(R.string.issue_body, model.trim(), d.androidRelease, d.sdk, d.versionName, d.build))
        }
    }

    /** Address for a new issue, title blank and body pre-filled; parameters are URL-encoded (space written as %20). */
    fun issueUrl(d: Device): String = "$NEW_ISSUE?title=&body=${encode(issueBody(d))}"

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
