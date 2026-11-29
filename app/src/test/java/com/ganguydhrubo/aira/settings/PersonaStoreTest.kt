package com.ganguydhrubo.aira.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.ganguydhrubo.aira.core.prompt.PersonaStyle
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PersonaStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun store(dir: File = tmp.root) = PersonaStore(dir)

    @Test fun addPersistsAcrossInstances() {
        val dir = tmp.newFolder("p")
        val a = store(dir)
        val p = a.add("Writing helper", "Outline first", "Give the conclusion first, then expand.").getOrThrow()
        assertEquals(listOf(p), a.personas.value)
        assertEquals(listOf(p), store(dir).personas.value)
        assertTrue(File(dir, "personas.json").readText().contains("\"version\": 1"))
    }

    @Test fun updateBumpsRevisionAndKeepsCreatedAt() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        val p = s.add("P", "", "a").getOrThrow()
        val next = s.update(p.copy(name = "Q", prompt = "b")).getOrThrow()
        assertEquals(p.createdAt, next.createdAt)
        assertEquals(p.revision + 1, next.revision)
        assertEquals("Q", store(dir).get(p.id)?.name)
    }

    @Test fun duplicateGetsNewIdAndRevision() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        val p = s.add("P", "", "a").getOrThrow()
        val copy = s.duplicate(p.id).getOrThrow()
        assertNotEquals(p.id, copy.id)
        assertEquals(1, copy.revision)
        assertFalse(copy.builtin)
        assertEquals(2, store(dir).personas.value.size)
    }

    /** Options are stored with the persona and go along with copy and rename; a persona with only options and no instructions can also be saved. */
    @Test fun styleIsStoredAndCarriedByUpdateAndDuplicate() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        val style = PersonaStyle(base = PersonaStyle.Base.Crisp, emoji = PersonaStyle.Level.Less)
        val p = s.add("Crisp", "", "", style).getOrThrow()
        assertEquals(style, store(dir).get(p.id)?.style)
        assertTrue(File(dir, "personas.json").readText().contains("\"base\": \"crisp\""))
        val renamed = s.update(p.copy(name = "Crisper")).getOrThrow()
        assertEquals(style, renamed.style)
        val changed = s.update(renamed.copy(style = style.copy(length = PersonaStyle.Level.Less))).getOrThrow()
        assertEquals(PersonaStyle.Level.Less, store(dir).get(p.id)?.style?.length)
        assertEquals(changed.style, s.duplicate(p.id).getOrThrow().style)
    }

    /** A file saved before options were added has no style: it is read as usual, with all options at default. */
    @Test fun filesWrittenBeforeOptionsStillLoad() {
        val dir = tmp.newFolder("p")
        File(dir, "personas.json").writeText(
            """{"version":1,"personas":[{"id":"old-1","name":"Writing helper","description":"","prompt":"Give the conclusion first.","revision":3,"createdAt":1,"updatedAt":2,"builtin":false}]}""",
        )
        val p = store(dir).get("old-1")!!
        assertEquals("Give the conclusion first.", p.prompt)
        assertEquals(3, p.revision)
        assertTrue(p.style.isDefault)
    }

    /** Unknown option values (from a later version or a hand-edited file) are read as default; the file is not renamed to .bad, and the other personas are still there. */
    @Test fun unknownOptionValuesLoadAsDefaultInsteadOfInvalidatingTheFile() {
        val dir = tmp.newFolder("p")
        File(dir, "personas.json").writeText(
            """{"version":1,"personas":[
              {"id":"a","name":"A","prompt":"x","style":{"base":"sarcastic","emoji":"more","length":"huge","future":true}},
              {"id":"b","name":"B","prompt":"y","style":{"base":"warm"}}]}""",
        )
        val s = store(dir)
        assertEquals(PersonaStyle(emoji = PersonaStyle.Level.More), s.get("a")?.style)
        assertEquals(PersonaStyle(base = PersonaStyle.Base.Warm), s.get("b")?.style)
        assertEquals(listOf("personas.json"), dir.list()!!.toList())
    }

    /** The persona in use chosen in settings: remembered, can only point to one in the list, and deleting it goes back to none in use. */
    @Test fun activePersonaPersistsAndClearsWhenDeleted() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        assertNull(s.activeId.value)
        assertNull(s.active())
        val a = s.add("A", "", "a").getOrThrow()
        val b = s.add("B", "", "b").getOrThrow()
        assertNull("adding does not select", s.activeId.value)
        assertFalse(s.setActive("missing"))
        assertTrue(s.setActive(a.id))
        assertEquals(a, s.active())
        assertEquals(a.id, store(dir).activeId.value)
        // Changing content does not change which is in use; what is in use returns the updated copy
        val renamed = s.update(a.copy(name = "A2")).getOrThrow()
        assertEquals(renamed, store(dir).active())
        // Deleting another one has no effect; deleting the one in use clears it in the same disk write
        assertTrue(s.delete(b.id))
        assertEquals(a.id, s.activeId.value)
        assertTrue(s.delete(a.id))
        assertNull(s.activeId.value)
        assertNull(store(dir).activeId.value)
        assertTrue(s.setActive(null))
    }

    /** An old file has no active; in a hand-edited file active points to a persona that does not exist: both count as none in use, and the file is read as usual. */
    @Test fun missingOrDanglingActiveMeansNothingInUse() {
        val old = tmp.newFolder("old")
        File(old, "personas.json").writeText("""{"version":1,"personas":[{"id":"a","name":"A","prompt":"x"}]}""")
        assertNull(store(old).activeId.value)
        assertEquals("A", store(old).get("a")?.name)
        val dangling = tmp.newFolder("dangling")
        File(dangling, "personas.json").writeText("""{"version":1,"active":"gone","personas":[{"id":"a","name":"A","prompt":"x"}]}""")
        assertNull(store(dangling).activeId.value)
        assertEquals(listOf("personas.json"), dangling.list()!!.toList())
    }

    /** The persona page edits the one in use directly: when there is none, the first change creates one and sets it in use; a change that equals the default creates nothing. */
    @Test fun editActiveCreatesOnTheFirstRealChangeThenUpdatesInPlace() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        // Tapping "Default" which is already selected: nothing is left behind
        s.editActive("My style") { it.copy(style = it.style.copy(base = PersonaStyle.Base.Default)) }.getOrThrow()
        assertTrue(s.personas.value.isEmpty())
        assertNull(s.activeId.value)
        assertFalse(File(dir, "personas.json").exists())

        val first = s.editActive("My style") { it.copy(style = it.style.copy(base = PersonaStyle.Base.Crisp)) }.getOrThrow()
        assertEquals("My style", first.name)
        assertEquals(first.id, store(dir).activeId.value)
        assertEquals(1, first.revision)

        val second = s.editActive("Not used") { it.copy(style = it.style.copy(emoji = PersonaStyle.Level.Less)) }.getOrThrow()
        assertEquals(first.id, second.id)
        assertEquals("My style", second.name)
        assertEquals(2, second.revision)
        assertEquals(PersonaStyle(base = PersonaStyle.Base.Crisp, emoji = PersonaStyle.Level.Less), store(dir).active()?.style)
        assertEquals(1, s.personas.value.size)

        // Tapping a tier that is already selected again: no write, no revision bump
        val same = s.editActive("Not used") { it.copy(style = it.style.copy(emoji = PersonaStyle.Level.Less)) }.getOrThrow()
        assertEquals(2, same.revision)
        assertEquals(second.updatedAt, same.updatedAt)
    }

    /** Several saved but none in use (this is how it looks after upgrading from the per-conversation binding version): the first change creates one and selects it, the existing ones are untouched. */
    @Test fun editActiveWithSavedPersonasButNoneInUseAddsANewOneAndLeavesTheRestAlone() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        val old = s.add("Crisp", "", "", PersonaStyle(base = PersonaStyle.Base.Crisp)).getOrThrow()
        assertNull(s.activeId.value)
        val created = s.editActive("My style") { it.copy(style = it.style.copy(base = PersonaStyle.Base.Playful)) }.getOrThrow()
        assertNotEquals(old.id, created.id)
        assertEquals("My style", created.name)
        assertEquals(created.id, store(dir).activeId.value)
        assertEquals(old, store(dir).get(old.id))
        assertEquals(2, s.personas.value.size)
    }

    /** The nickname is stored with the persona; changing only the nickname also counts as a real change (creates one and puts it in use); nicknames with symbols or that are too long cannot be saved. */
    @Test fun nicknameIsStoredAndValidated() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        val p = s.editActive("My style") { it.copy(nickname = "Kaguya") }.getOrThrow()
        assertEquals("Kaguya", store(dir).active()?.nickname)
        assertEquals("Kaguya", p.assistant)
        assertFalse(p.changesNothing)
        assertTrue(s.editActive("x") { it.copy(nickname = "Kaguya!") }.isFailure)
        assertTrue(s.editActive("x") { it.copy(nickname = "x".repeat(17)) }.isFailure)
        assertEquals("Kaguya", s.active()?.nickname)
        // Clearing it means the default Aira; everything else in this one is also default, so nothing changes
        val cleared = s.editActive("x") { it.copy(nickname = "") }.getOrThrow()
        assertEquals("Aira", cleared.assistant)
        assertTrue(cleared.changesNothing)
    }

    /** A nickname set to just Aira with everything else default: same as no change, nothing created. An old file without nickname: treated as Aira. */
    @Test fun defaultNicknameChangesNothing() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        s.editActive("My style") { it.copy(nickname = " Aira ") }.getOrThrow()
        assertTrue(s.personas.value.isEmpty())
        File(dir, "personas.json").writeText("""{"version":1,"personas":[{"id":"a","name":"A","prompt":"x"}]}""")
        assertEquals("Aira", store(dir).get("a")?.assistant)
    }

    /** A newly created one is in use right away; rename only changes the name; the name of a copy is given by the UI and it is not in use. */
    @Test fun createRenameAndDuplicate() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        val a = s.create(" Work ").getOrThrow()
        assertEquals("Work", a.name)
        assertEquals(a.id, s.activeId.value)
        assertTrue(a.style.isDefault)
        val renamed = s.rename(a.id, "Office").getOrThrow()
        assertEquals("Office", store(dir).get(a.id)?.name)
        assertEquals(a.id, s.activeId.value)
        assertTrue(s.rename(a.id, "  ").isFailure)
        assertTrue(s.rename(a.id, "x".repeat(41)).isFailure)
        assertEquals("Office", s.get(a.id)?.name)
        val copy = s.duplicate(a.id) { "$it copy" }.getOrThrow()
        assertEquals("Office copy", copy.name)
        assertEquals(renamed.id, s.activeId.value)
        val long = s.create("y".repeat(40)).getOrThrow()
        assertEquals(40, s.duplicate(long.id) { "$it copy" }.getOrThrow().name.length)
    }

    /** At most 20: at the limit, create, copy and first change all stop adding. */
    @Test fun thereIsAnUpperLimitOnHowManyAreKept() {
        val s = store(tmp.newFolder("p"))
        repeat(PersonaStore.MAX_PERSONAS) { assertTrue(s.add("P$it", "", "x").isSuccess) }
        assertTrue(s.add("more", "", "x").isFailure)
        assertTrue(s.create("more").isFailure)
        assertTrue(s.duplicate(s.personas.value.first().id).isFailure)
        assertTrue(s.editActive("My style") { it.copy(prompt = "Shorter") }.isFailure)
        assertEquals(PersonaStore.MAX_PERSONAS, s.personas.value.size)
    }

    @Test fun deleteRemovesOnlyThatPersona() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        val a = s.add("A", "", "a").getOrThrow()
        val b = s.add("B", "", "b").getOrThrow()
        assertTrue(s.delete(a.id))
        assertNull(s.get(a.id))
        assertEquals(listOf(b), store(dir).personas.value)
        assertFalse(s.delete("missing"))
    }

    @Test fun invalidInputIsRejected() {
        val dir = tmp.newFolder("p")
        val s = store(dir)
        assertTrue(s.add("", "", "a").isFailure)
        assertTrue(s.add("x".repeat(PersonaPromptLimit.NAME + 1), "", "a").isFailure)
        assertTrue(s.add("P", "x".repeat(PersonaStore.MAX_DESCRIPTION + 1), "a").isFailure)
        assertTrue(s.add("P", "", "x".repeat(PersonaPromptLimit.CHARS + 1)).isFailure)
        assertTrue(s.personas.value.isEmpty())
    }

    @Test fun corruptFileIsSetAside() {
        val dir = tmp.newFolder("p")
        File(dir, "personas.json").writeText("{not json")
        val s = store(dir)
        assertTrue(s.personas.value.isEmpty())
        assertTrue(dir.listFiles().orEmpty().any { it.name.startsWith("personas.json.bad-") })
    }

    @Test fun emptyPromptIsAllowed() {
        val dir = tmp.newFolder("p")
        val p = store(dir).add("P", "", "").getOrThrow()
        assertEquals("", p.prompt)
    }

    @Test fun idsAreValidated() {
        assertTrue(PersonaStore.isValidId("abc-123_X"))
        assertFalse(PersonaStore.isValidId("../escape"))
        assertFalse(PersonaStore.isValidId(""))
        assertFalse(PersonaStore.isValidId(null))
    }

    /** The limits used in tests, matching the constants in PersonaPrompt; when renaming, change only this one place. */
    private object PersonaPromptLimit {
        const val NAME = com.ganguydhrubo.aira.core.prompt.PersonaPrompt.MAX_NAME
        const val CHARS = com.ganguydhrubo.aira.core.prompt.PersonaPrompt.MAX_PROMPT_CHARS
    }
}
