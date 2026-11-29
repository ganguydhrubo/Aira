package com.ganguydhrubo.aira.export

import com.ganguydhrubo.aira.core.export.ExportWarning
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** A text preview returns the content directly; an HTML preview hands the ownership of this staging directory to the caller. */
sealed interface ExportPreview {
    val warnings: List<ExportWarning>

    data class Text(
        val formatId: String,
        val text: String,
        override val warnings: List<ExportWarning>,
        val truncated: Boolean = false,
    ) : ExportPreview

    data class Html(
        val directory: File,
        val entry: String,
        override val warnings: List<ExportWarning>,
    ) : ExportPreview {
        private val released = AtomicBoolean(false)

        /** Called when the preview is closed or the panel is left; releasing repeatedly does not wrongly delete the directory of a later preview. */
        fun release() {
            if (released.compareAndSet(false, true)) directory.deleteRecursively()
        }
    }
}
