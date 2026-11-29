package com.ganguydhrubo.aira.browser

/** The types a web file chooser gives -> the MIME types of the system chooser. */
object ChooserMimeTypes {
    /**
     * An extension (starting with `.`) is handed to [mimeOf] to be turned into a MIME, others are kept as they are; empty ones are dropped; when there is none, all types are used.
     */
    fun of(acceptTypes: List<String>, mimeOf: (String) -> String?): List<String> {
        val types = acceptTypes.mapNotNull { raw ->
            val t = raw.trim()
            when {
                t.isEmpty() -> null
                t.startsWith(".") -> mimeOf(t.removePrefix(".").lowercase())
                else -> t
            }
        }.distinct()
        return types.ifEmpty { listOf("*/*") }
    }
}
