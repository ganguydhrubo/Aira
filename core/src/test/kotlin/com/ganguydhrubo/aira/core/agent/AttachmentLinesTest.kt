package com.ganguydhrubo.aira.core.agent

import org.junit.Assert.assertEquals
import org.junit.Test

/** How attachment lines are written: the words first and one line per attachment after, taken apart again; the old wording, and words that merely look like attachment lines. */
class AttachmentLinesTest {
    @Test fun composeWritesWhatParseReads() {
        val files = listOf("/workspace/inbox/a.png" to "3 KB", "/workspace/inbox/b.docx" to "1.0 MB")
        val text = AttachmentLines.compose("Check this", files)
        assertEquals("Check this\nAttachment: /workspace/inbox/a.png(3 KB)\nAttachment: /workspace/inbox/b.docx(1.0 MB)", text)
        assertEquals(AttachmentLines.Parsed(files, "Check this"), AttachmentLines.parse(text))
        assertEquals("Attachment: /workspace/inbox/a.png(3 KB)", AttachmentLines.compose("", listOf("/workspace/inbox/a.png" to "3 KB")))
    }

    // The wording stored in old conversations: a name with parentheses, only attachments and no words, size in bytes
    @Test fun oldMessagesParseTheSameWay() {
        assertEquals(
            AttachmentLines.Parsed(listOf("/workspace/inbox/report (1).csv" to "2 KB", "/workspace/inbox/x" to "512 B"), ""),
            AttachmentLines.parse("Attachment: /workspace/inbox/report (1).csv(2 KB)\nAttachment: /workspace/inbox/x(512 B)"),
        )
    }

    @Test fun linesThatOnlyLookLikeAttachmentsStayInTheWords() {
        for (t in listOf("Attachment: /etc/passwd(1 KB)", "Attachment: /workspace/inbox/a.pdf", "Attachment: /workspace/inbox/a.pdf(huge)", "Look at Attachment: /workspace/inbox/a.pdf(1 KB)")) {
            assertEquals(t, AttachmentLines.Parsed(emptyList(), t), AttachmentLines.parse(t))
        }
        assertEquals(AttachmentLines.Parsed(emptyList(), "An ordinary sentence"), AttachmentLines.parse("  An ordinary sentence "))
    }
}
