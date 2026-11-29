package com.ganguydhrubo.aira.files.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryFileActionsTest {
    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8).size

    /** The copy together with `.tmp` must fit within the 255 bytes of a file name, with the extension kept (it is put into a draft and previewed, and the type is recognised from it) and characters not split. */
    @Test fun copyNameKeepsTheExtensionAndFitsTheFileSystem() {
        val ascii = LibraryFileActions.copyName("r".repeat(230) + ".xlsx")
        assertTrue(ascii, ascii.endsWith(".xlsx"))
        assertTrue(bytes("$ascii.tmp") <= 255)

        // Cut by bytes: 83 characters of 3 bytes each plus .pdf is 253 bytes, and adding .tmp goes over
        val cjk = LibraryFileActions.copyName("€".repeat(83) + ".pdf")
        assertTrue(cjk, cjk.endsWith(".pdf"))
        assertTrue(bytes("$cjk.tmp") <= 255)

        // When cut to 240 bytes the emoji does not fit and is dropped whole, leaving no half of it
        assertEquals("a".repeat(233) + ".txt", LibraryFileActions.copyName("a".repeat(233) + "\uD83D\uDE00" + ".txt"))

        assertEquals("contract.pdf", LibraryFileActions.copyName("contract.pdf"))
        assertEquals("a_b.txt", LibraryFileActions.copyName("a/b.txt"))
        assertEquals("attachment", LibraryFileActions.copyName(".."))
    }
}
