package com.ganguydhrubo.aira.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceRefTest {
    @Test
    fun outputRefsParsedSplitsPhotosAndFiles() {
        val p = outputRefsParsed("See the picture ![pic](/workspace/a.png) and [report](/workspace/b.csv)")
        assertEquals(listOf("/workspace/a.png"), p.photos.map { it.path })
        assertEquals(listOf("/workspace/b.csv"), p.files.map { it.path })
    }

    @Test
    fun outputRefsParsedDropsEscape() {
        val p = outputRefsParsed("![x](/workspace/../x) ![y](/workspace/a.png)")
        assertEquals(listOf("/workspace/a.png"), p.photos.map { it.path })
    }

    @Test
    fun outputRefsParsedDecodesPercentEscapes() {
        val p = outputRefsParsed("[a](/workspace/my%20report.csv) ![pic](/workspace/caf%C3%A9.png)")
        assertEquals(listOf("/workspace/café.png"), p.photos.map { it.path })
        assertEquals(listOf("/workspace/my report.csv"), p.files.map { it.path })
    }

    @Test
    fun outputRefsParsedDropsEncodedEscape() {
        val p = outputRefsParsed("[x](/workspace/%2E%2E/x) ![y](/workspace/a.png)")
        assertEquals(listOf("/workspace/a.png"), p.photos.map { it.path })
        assertEquals(emptyList<String>(), p.files.map { it.path })
    }
}
