package com.ganguydhrubo.aira.proactive

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeAllowStoreTest {
    private fun tempFile() = File(Files.createTempDirectory("allow").toFile(), "proactive-allow.json")

    @Test fun emptyByDefault() = assertEquals(emptySet<String>(), NoticeAllowStore(tempFile()).current())

    @Test fun roundTrip() {
        val f = tempFile()
        val store = NoticeAllowStore(f)
        store.setAllowed("com.tencent.mm", true)
        store.setAllowed("com.example", true)
        store.setAllowed("com.example", false)
        assertEquals(setOf("com.tencent.mm"), store.state.value)
        assertEquals(setOf("com.tencent.mm"), NoticeAllowStore(f).current())
        assertEquals(false, File(f.parentFile, f.name + ".tmp").exists())
    }

    // An unreadable list counts as empty (better to read less), but it must be possible to say "this was not read, the user did not select none": elsewhere nothing may be deleted on the strength of it
    @Test fun unreadableFileReadsAsEmptyAndSaysSo() {
        val f = tempFile()
        f.parentFile.mkdirs()
        assertEquals(true, NoticeAllowStore(f).readable)
        for (bad in listOf("{not json", "", """{"version":2,"allowed":["a"]}""")) {
            f.writeText(bad)
            val store = NoticeAllowStore(f)
            assertEquals(bad, emptySet<String>(), store.current())
            assertEquals(bad, false, store.readable)
        }
        // Really empty: readable
        f.writeText("""{"version":1,"allowed":[]}""")
        assertEquals(true, NoticeAllowStore(f).readable)
        // The user changed the list: written as usual, and readable afterwards
        f.writeText("{not json")
        val store = NoticeAllowStore(f)
        store.setAllowed("com.example", true)
        assertEquals(true, store.readable)
        assertEquals(setOf("com.example"), NoticeAllowStore(f).current())
        assertEquals(true, NoticeAllowStore(f).readable)
    }

    // ---- The list cannot be written (storage full and the like): lean towards reading less, and say honestly that it was not saved ----

    private class Revokes(override var allowRevoked: Set<String> = emptySet()) : AllowRevokes

    /** Make writing always fail: put a directory where the temp file goes (no need to change permissions or really fill the disk). */
    private fun breakWrites(f: File) = File(f.parentFile, f.name + ".tmp").mkdir()
    private fun mendWrites(f: File) = File(f.parentFile, f.name + ".tmp").delete()

    @Test fun failedRemovalStillStopsReadingAndIsReported() {
        val f = tempFile()
        val store = NoticeAllowStore(f)
        assertTrue(store.setAllowed("com.chat", true))
        assertTrue(store.setAllowed("com.other", true))
        breakWrites(f)
        // Does not throw; says it was not saved; this run already stops reading it, and other apps are unaffected
        assertFalse(store.setAllowed("com.chat", false))
        assertEquals(setOf("com.other"), store.current())
        // The file still has the old content: with memory alone, it would be read again after a restart
        assertEquals(setOf("com.chat", "com.other"), NoticeAllowStore(f).current())
        // Selecting again (the list looks unchanged) also rewrites; once it can be written, it is saved
        mendWrites(f)
        assertTrue(store.setAllowed("com.chat", false))
        assertEquals(setOf("com.other"), NoticeAllowStore(f).current())
    }

    @Test fun failedGrantIsNotApplied() {
        val f = tempFile()
        val store = NoticeAllowStore(f)
        assertTrue(store.setAllowed("com.other", true))
        breakWrites(f)
        assertFalse(store.setAllowed("com.chat", true))
        assertEquals(setOf("com.other"), store.current())
        assertEquals(setOf("com.other"), NoticeAllowStore(f).current())
    }

    // An app already in the list is set again (only the level changes): the list is unchanged, no file is written, and a failing write does not matter
    @Test fun unchangedListNeedsNoWrite() {
        val f = tempFile()
        val store = NoticeAllowStore(f)
        assertTrue(store.setAllowed("com.chat", true))
        assertTrue(store.setAllowed("com.other", true))
        breakWrites(f)
        assertTrue(store.setAllowed("com.chat", true))
        assertTrue(store.setAllowed("com.none", false))
        // After one "remove" was not saved, another app's level change still succeeds (it was already in the list and in the file)
        assertFalse(store.dirty)
        assertFalse(store.setAllowed("com.other", false))
        assertTrue(store.dirty)
        assertTrue(store.setAllowed("com.chat", true))
        assertEquals(setOf("com.chat"), store.current())
        // That "remove" is still not written: it can still be reported (the page keeps showing a notice based on it), and it stops being reported once written
        assertTrue(store.dirty)
        mendWrites(f)
        assertTrue(store.setAllowed("com.chat", true))
        assertFalse(store.dirty)
        assertEquals(setOf("com.chat"), NoticeAllowStore(f).current())
    }

    // An unsaved "do not read" is recorded in the preferences: after a restart it is honoured first (the file still has it), and it is no longer recorded once written
    @Test fun unsavedRemovalSurvivesARestart() {
        val f = tempFile()
        val revokes = Revokes()
        val store = NoticeAllowStore(f)
        assertTrue(AllowEdits.set(store, revokes, "com.chat", true))
        assertTrue(AllowEdits.set(store, revokes, "com.other", true))
        assertTrue(revokes.allowRevoked.isEmpty())
        breakWrites(f)
        assertFalse(AllowEdits.set(store, revokes, "com.chat", false))
        assertEquals(setOf("com.chat"), revokes.allowRevoked)

        // Restart, still cannot write: the file has it but the in-memory list does not; it is still remembered
        val second = NoticeAllowStore(f)
        assertEquals(setOf("com.chat", "com.other"), second.current())
        AllowEdits.replay(second, revokes)
        assertEquals(setOf("com.other"), second.current())
        assertEquals(setOf("com.chat"), revokes.allowRevoked)
        assertTrue(second.dirty)

        // Restart again, writing works now: it is written to the file and no longer remembered
        mendWrites(f)
        val third = NoticeAllowStore(f)
        AllowEdits.replay(third, revokes)
        assertEquals(setOf("com.other"), third.current())
        assertEquals(setOf("com.other"), NoticeAllowStore(f).current())
        assertTrue(revokes.allowRevoked.isEmpty())
    }

    // After an unsaved "do not read" the user selects it again: it is read only once saved, and it is no longer remembered as to be removed
    @Test fun grantingAgainClearsTheUnsavedRemoval() {
        val f = tempFile()
        val revokes = Revokes()
        val store = NoticeAllowStore(f)
        AllowEdits.set(store, revokes, "com.chat", true)
        breakWrites(f)
        assertFalse(AllowEdits.set(store, revokes, "com.chat", false))
        // Still cannot write: it cannot be added back, it is still not read and still remembered
        assertFalse(AllowEdits.set(store, revokes, "com.chat", true))
        assertEquals(emptySet<String>(), store.current())
        assertEquals(setOf("com.chat"), revokes.allowRevoked)
        mendWrites(f)
        assertTrue(AllowEdits.set(store, revokes, "com.chat", true))
        assertEquals(setOf("com.chat"), store.current())
        assertTrue(revokes.allowRevoked.isEmpty())
        val next = NoticeAllowStore(f)
        AllowEdits.replay(next, revokes)
        assertEquals(setOf("com.chat"), next.current())
    }
}
