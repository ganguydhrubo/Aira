package com.ganguydhrubo.aira.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileStoreTest {
    private class Backend : ProfileBackend {
        var rows = emptyList<ProfileEntry>()
        override fun read() = rows
        override fun write(entries: List<ProfileEntry>) { rows = entries }
    }

    @Test fun addReplaceDeleteAndFrozenSnapshot() {
        val db = Backend()
        var next = 0
        val store = ProfileStore(db, { 100L }, { (++next).toString() }, capacity = 2)
        assertTrue(store.add("The user likes quiet hotels.") is ProfileChange.Applied)
        val frozen = store.snapshot()
        assertTrue(store.replace("quiet", "convenient") is ProfileChange.Applied)
        assertEquals("The user likes quiet hotels.", frozen.single().text)
        assertEquals("The user likes convenient hotels.", store.snapshot().single().text)
        assertEquals(ProfileStatus.superseded, db.rows.first().status)
        assertTrue(store.delete("convenient") is ProfileChange.Applied)
        assertTrue(store.snapshot().isEmpty())
    }

    @Test fun fullAndAmbiguousNeverEvict() {
        val db = Backend()
        var next = 0
        val store = ProfileStore(db, { 1L }, { (++next).toString() }, capacity = 2)
        store.add("The user likes light meals.")
        store.add("The user likes light drinks.")
        val full = store.add("The user does not eat spicy food.") as ProfileChange.Rejected
        assertEquals("profile_full", full.code)
        assertEquals(2, full.existing.size)
        assertEquals("match_not_unique", (store.replace("light", "salty") as ProfileChange.Rejected).code)
        assertEquals(2, store.snapshot().size)
    }
}
