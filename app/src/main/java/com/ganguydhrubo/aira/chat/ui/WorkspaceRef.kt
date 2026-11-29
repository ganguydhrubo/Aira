package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.workspace.SandboxPaths
import com.ganguydhrubo.aira.ui.MarkdownModel

/** Turns `/workspace/...` references extracted from a reply into attachment render models (photos and files separated, size left blank); out-of-bounds (`..`) references are dropped. */
fun outputRefsParsed(answer: String): AttachmentMessage.Parsed {
    val items = MarkdownModel.workspaceRefs(answer)
        .filter { SandboxPaths.normalize(it) != null }
        .map { AttachmentMessage.Item(it, size = "") }
    return AttachmentMessage.Parsed(photos = items.filter { it.photo }, files = items.filterNot { it.photo }, words = "")
}
