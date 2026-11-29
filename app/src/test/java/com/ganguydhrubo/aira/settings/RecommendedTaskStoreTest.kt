package com.ganguydhrubo.aira.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecommendedTaskStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var nextId = 0
    private fun store(name: String = "recommended-tasks.json") =
        RecommendedTaskStore(File(tmp.root, name)) { "id-${nextId++}" }

    @Test fun seedsOnceAndKeepsEditsAcrossReload() {
        val file = File(tmp.root, "recommended-tasks.json")
        val first = RecommendedTaskStore(file) { "id-${nextId++}" }
        first.ensureLoaded { listOf("Summarise group messages" to "Open the chat app and summarise today's messages.", "  " to " ") }
        assertEquals(listOf("Summarise group messages"), first.tasks.value.map { it.title })
        assertNull(first.update("id-0", "Summary", "Open the chat app and summarise today's messages.\nList what needs a reply."))
        assertNull(first.add("Another one", "Another prompt"))
        assertNull(first.delete("id-0"))

        val second = RecommendedTaskStore(file) { "New" }
        second.ensureLoaded { listOf("Should not come back" to "Should not come back") }
        assertEquals(listOf("Another one" to "Another prompt"), second.tasks.value.map { it.title to it.prompt })
        assertFalse(file.readText().contains("Should not come back"))
        assertFalse(File(tmp.root, "recommended-tasks.json.tmp").exists())
    }

    @Test fun reorderedTasksPersistAndStaleOrdersCannotLoseTasks() {
        val tasks = store()
        tasks.ensureLoaded { listOf("One" to "Prompt one", "Two" to "Prompt two", "Three" to "Prompt three") }
        val original = tasks.tasks.value
        val order = original.map { it.id }.reversed()
        assertNull(tasks.reorder(order))
        val reloaded = store()
        reloaded.ensureLoaded { emptyList() }
        assertEquals(order, reloaded.tasks.value.map { it.id })
        assertEquals(RecommendedTaskError.SaveFailed, tasks.reorder(order.dropLast(1)))
        assertEquals(RecommendedTaskError.SaveFailed, tasks.reorder(listOf(order[0], order[0], order[1])))
        assertEquals(order, tasks.tasks.value.map { it.id })
        val file = File(tmp.root, "recommended-tasks.json")
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        assertEquals(RecommendedTaskError.SaveFailed, tasks.reorder(original.map { it.id }))
        assertEquals(order, tasks.tasks.value.map { it.id })
    }

    @Test fun emptyListStaysEmpty() {
        val file = File(tmp.root, "recommended-tasks.json")
        val first = RecommendedTaskStore(file) { "id" }
        first.ensureLoaded { listOf("Default" to "Default prompt") }
        assertNull(first.delete("id"))
        assertEquals("[]", file.readText())

        val second = RecommendedTaskStore(file) { "New" }
        second.ensureLoaded { listOf("Default" to "Default prompt") }
        assertTrue(second.tasks.value.isEmpty())
        assertFalse(second.unreadable.value)
    }

    @Test fun trimsEndsButKeepsInternalSpacingAndDuplicateTitles() {
        val tasks = store()
        tasks.ensureLoaded { emptyList() }
        assertNull(tasks.add("  Summary  ", "  First part\n\nSecond part  "))
        assertNull(tasks.add("Summary", "Another part"))
        assertEquals(listOf("Summary" to "First part\n\nSecond part", "Summary" to "Another part"), tasks.tasks.value.map { it.title to it.prompt })
        val reloaded = RecommendedTaskStore(File(tmp.root, "recommended-tasks.json")) { "New" }
        reloaded.ensureLoaded { emptyList() }
        assertEquals(tasks.tasks.value, reloaded.tasks.value)
    }

    @Test fun rejectsBlankAndOverlongTextWithoutWriting() {
        val tasks = store()
        tasks.ensureLoaded { emptyList() }
        assertEquals(RecommendedTaskError.BlankTitle, tasks.add("  ", "Prompt"))
        assertEquals(RecommendedTaskError.BlankPrompt, tasks.add("Title", " \n "))
        assertEquals(RecommendedTaskError.TooLong, tasks.add("t".repeat(RecommendedTaskStore.TITLE_MAX + 1), "Prompt"))
        assertEquals(RecommendedTaskError.TooLong, tasks.add("😀".repeat(RecommendedTaskStore.TITLE_MAX + 1), "Prompt"))
        assertNull(tasks.add("😀".repeat(RecommendedTaskStore.TITLE_MAX), "Short"))
        assertEquals(RecommendedTaskError.TooLong, tasks.update("id-0", "Title", "x".repeat(RecommendedTaskStore.PROMPT_MAX + 1)))
        assertEquals("Short", tasks.tasks.value.single().prompt)
    }

    @Test fun stopsAtTheTaskLimit() {
        val tasks = store()
        tasks.ensureLoaded { emptyList() }
        repeat(RecommendedTaskStore.MAX_TASKS) { assertNull(tasks.add("Title$it", "Prompt$it")) }
        assertEquals(RecommendedTaskError.TooMany, tasks.add("One more", "One more"))
        assertEquals(RecommendedTaskStore.MAX_TASKS, tasks.tasks.value.size)
    }

    @Test fun corruptFileIsKeptUntilTheUserDiscardsIt() {
        val file = File(tmp.root, "recommended-tasks.json")
        file.writeText("{not a list")
        val tasks = RecommendedTaskStore(file) { "id" }
        tasks.ensureLoaded { listOf("Default" to "Default prompt") }
        assertTrue(tasks.unreadable.value)
        assertTrue(tasks.tasks.value.isEmpty())
        assertEquals(RecommendedTaskError.Unreadable, tasks.add("New", "New prompt"))
        assertEquals("{not a list", file.readText())

        assertNull(tasks.discardUnreadable())
        assertFalse(tasks.unreadable.value)
        assertEquals("[]", file.readText())
        val reloaded = RecommendedTaskStore(file) { "New" }
        reloaded.ensureLoaded { listOf("Default" to "Default prompt") }
        assertTrue(reloaded.tasks.value.isEmpty())
    }

    @Test fun failedSaveLeavesThePreviousListUntouched() {
        val file = File(tmp.root, "recommended-tasks.json")
        val tasks = RecommendedTaskStore(file) { "id-${nextId++}" }
        tasks.ensureLoaded { listOf("Original" to "Original prompt") }
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        assertEquals(RecommendedTaskError.SaveFailed, tasks.add("New", "New prompt"))
        assertEquals(listOf("Original"), tasks.tasks.value.map { it.title })
    }
    @Test fun retiredSeedIsRemovedOnlyWhenUntouched() {
        val file = File(tmp.root, "recommended-tasks.json")
        file.writeText(
            """[{"id":"a","title":"Summarise PDF","prompt":"Turn the PDF I send into a one-paragraph summary"},""" +
                """{"id":"b","title":"Set a few alarms","prompt":"Set alarms for tomorrow morning at 9:40, 9:50 and 10:00"},""" +
                """{"id":"c","title":"My own task","prompt":"Turn the PDF I send into a one-paragraph summary"}]""",
        )
        val retired = listOf("Summarise PDF" to "Turn the PDF I send into a one-paragraph summary")
        val tasks = RecommendedTaskStore(file)
        tasks.ensureLoaded(seed = { emptyList() }, retired = { retired })
        // Retired examples that were not touched are removed; one with the same prompt but a title the user wrote is kept
        assertEquals(listOf("Set a few alarms", "My own task"), tasks.tasks.value.map { it.title })
        // After the user adds one and it is written back to the file, the retired ones no longer show up in what is read
        assertNull(tasks.add("New", "New prompt"))
        val reopened = RecommendedTaskStore(file)
        reopened.ensureLoaded(seed = { emptyList() }, retired = { retired })
        assertEquals(listOf("Set a few alarms", "My own task", "New"), reopened.tasks.value.map { it.title })
    }

    @Test fun legacyMarkersStayLiteralAndFillInOptInSurvivesReloadAndEdit() {
        val file = File(tmp.root, "tasks.json")
        file.writeText("""[{"id":"old","title":"Old task","prompt":"Keep {{asis}}"}]""")
        val tasks = RecommendedTaskStore(file)
        tasks.ensureLoaded { emptyList() }
        assertFalse(tasks.tasks.value.single().fillIn)
        assertNull(tasks.add("Organise requests", "Check {{contact}}", fillIn = true))
        val id = tasks.tasks.value.last().id
        assertNull(tasks.update(id, "Organise new requests", "Check recent messages from {{contact}}"))
        val reopened = RecommendedTaskStore(file).also { it.ensureLoaded { emptyList() } }
        assertFalse(reopened.tasks.value.first().fillIn)
        assertTrue(reopened.tasks.value.last().fillIn)
        assertEquals(tasks.tasks.value, reopened.tasks.value)
        assertNull(reopened.update(id, "Ordinary task", "Check {{contact}}", fillIn = false))
        assertFalse(reopened.tasks.value.last().fillIn)
    }

    @Test fun tooManyFieldsDoNotOverwriteStoredTasks() {
        val tasks = store()
        tasks.ensureLoaded { emptyList() }
        assertNull(tasks.add("Existing", "{{contact}}", fillIn = true))
        val before = tasks.tasks.value
        val prompt = (1..TaskTemplate.MAX_FIELDS + 1).joinToString { "{{field$it}}" }
        assertEquals(RecommendedTaskError.TooManyFields, tasks.add("Added", prompt, fillIn = true))
        assertEquals(RecommendedTaskError.TooManyFields, tasks.update(before.single().id, "Changed", prompt))
        assertEquals(before, tasks.tasks.value)
        assertNull(tasks.add("Plain text", prompt))
    }

}
