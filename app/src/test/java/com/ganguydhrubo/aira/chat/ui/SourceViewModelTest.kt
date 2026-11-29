package com.ganguydhrubo.aira.chat.ui

import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.safety.verify.AnswerSource
import com.ganguydhrubo.aira.record.RunStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceViewModelTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { RunStore(tmp.root.resolve("files"), { null }, 30, { 1L }) { it } }

    @Test fun mapsSavedSourceToObservedTextAndScreenshot() {
        val run = store.open("Look at the page")
        run.event(RunEvent.Observed(1, 2, "The page shows a balance of 10 dollars", id = 7, title = "Balance"))
        run.media(3, byteArrayOf(1, 2, 3))
        run.event(RunEvent.Sources(2, listOf(AnswerSource(7, "read", "com.example.bank", "Balance", 2, listOf(3)))))
        run.close()
        val vm = SourceViewModel(store, run.runId, null) { "Bank" }
        val item = vm.load().entries.single()
        assertEquals("Bank", item.place)
        assertEquals("The page shows a balance of 10 dollars", item.text)
        assertEquals(listOf(3), item.screenshots)
        assertTrue(vm.screen(3)?.isFile == true)
    }

    @Test fun oldAnswerKeepsLegacyTextWhenThereIsNoRun() {
        val page = SourceViewModel(store, null, "Original basis").load()
        assertEquals("Original basis", page.legacyText)
        assertEquals(emptyList<SourceEntry>(), page.entries)
        assertNull(SourceViewModel(store, null, null).screen(1))
    }
}
