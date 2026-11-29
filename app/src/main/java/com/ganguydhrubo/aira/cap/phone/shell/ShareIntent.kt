package com.ganguydhrubo.aira.cap.phone.shell

import android.content.ClipData
import android.content.Intent
import android.net.Uri

/** Text sharing: Android's ACTION_SEND, type text/plain, text in EXTRA_TEXT, handed to one package only. */
object ShareIntent {
    const val TYPE = "text/plain"

    fun of(packageName: String, text: String): Intent = Intent(Intent.ACTION_SEND).setType(TYPE).putExtra(Intent.EXTRA_TEXT, text)
        .setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** File sharing: ACTION_SEND + EXTRA_STREAM, handed to one package only; the content URI may be read by the other side. */
    fun ofFile(packageName: String, uri: Uri, mime: String, text: String?): Intent = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .setPackage(packageName)
        .apply {
            if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
            setClipData(ClipData.newRawUri(null, uri))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    /**
     * The arguments of `am start` when the system interface cannot be used (not interpreted by shell, the text is one argument as it is). [component] is the short name of the page
     * when this package has only one page that receives shares, and it is pointed at directly; when there are several only the package is restricted, and the system asks which to use.
     */
    fun amArgs(displayId: Int, packageName: String, text: String, component: String?): List<String> =
        listOf("am", "start", "--display", "$displayId", "-a", Intent.ACTION_SEND, "-t", TYPE, "--es", Intent.EXTRA_TEXT, text) +
            (component?.let { listOf("-n", it) } ?: listOf("-p", packageName))

    /** The `am start` arguments for file sharing: EXTRA_STREAM is passed with `--eu`, and the other side is allowed to read this content URI. */
    fun amArgsFile(displayId: Int, packageName: String, uri: Uri, mime: String, text: String?, component: String?): List<String> =
        listOf("am", "start", "--display", "$displayId", "-a", Intent.ACTION_SEND, "-t", mime,
            "--eu", Intent.EXTRA_STREAM, uri.toString(), "--grant-read-uri-permission") +
            (text?.takeIf { it.isNotBlank() }?.let { listOf("--es", Intent.EXTRA_TEXT, it) } ?: emptyList()) +
            (component?.let { listOf("-n", it) } ?: listOf("-p", packageName))
}
