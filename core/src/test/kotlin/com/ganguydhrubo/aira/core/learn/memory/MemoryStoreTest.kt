package com.ganguydhrubo.aira.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryStoreTest {
    private class FakePersistence(var stored: List<MemoryItem> = emptyList()) : MemoryPersistence {
        var saves = 0
        var failNext = false
        override fun load() = stored
        override fun save(items: List<MemoryItem>) {
            if (failNext) { failNext = false; throw java.io.IOException("disk full") }
            saves++; stored = items
        }
    }

    private var now = 1_000L
    private var seq = 0
    private fun store(p: FakePersistence = FakePersistence(), limit: Int = 500) =
        MemoryStore(p, clock = { now }, ids = { "id${++seq}" }, limit = limit)

    private val said = MemorySource(type = "user_said", quote = "No cilantro in takeaway", conversationId = "c1", atMs = 1L)

    private fun rejectCode(r: Result<*>) = (r.exceptionOrNull() as MemoryRejected).code

    @Test fun procedureStartsPendingOthersActive() {
        val s = store()
        assertEquals(MemoryStatus.active, s.add(MemoryKind.fact, "The user's mom is saved as Mom", listOf("mom"), said).getOrThrow().item.status)
        assertEquals(MemoryStatus.active, s.add(MemoryKind.preference, "No cilantro in takeaway", listOf("takeaway"), said).getOrThrow().item.status)
        assertEquals(MemoryStatus.pending, s.add(MemoryKind.procedure, "Compare prices before ordering takeaway", listOf("takeaway"), said).getOrThrow().item.status)
    }

    @Test fun limitEnforced() {
        val s = store(limit = 2)
        s.add(MemoryKind.fact, "one", emptyList(), said).getOrThrow()
        s.add(MemoryKind.procedure, "two", emptyList(), said).getOrThrow() // pending counts too
        assertEquals("memory_full", rejectCode(s.add(MemoryKind.fact, "three", emptyList(), said)))
        assertEquals(2, s.items.value.size)
    }

    @Test fun contentLengthEnforced() {
        val s = store()
        assertEquals("too_long", rejectCode(s.add(MemoryKind.fact, "   ", emptyList(), said)))
        assertEquals("too_long", rejectCode(s.add(MemoryKind.fact, "x".repeat(201), emptyList(), said)))
        assertTrue(s.add(MemoryKind.fact, "x".repeat(200), emptyList(), said).isSuccess)
        val id = s.items.value.single().id
        assertEquals("too_long", rejectCode(s.update(id, "x".repeat(201), null, null)))
    }

    @Test fun sensitiveRejected() {
        val s = store()
        assertEquals("sensitive", rejectCode(s.add(MemoryKind.fact, "payment password is 123456", emptyList(), said)))
        assertEquals("sensitive", rejectCode(s.add(MemoryKind.fact, "The user likes light food", listOf("verification code 8842"), said)))
        assertTrue(s.items.value.isEmpty())
    }

    @Test fun updateKeepsBeforeAndUndoRestores() {
        val s = store()
        val added = s.add(MemoryKind.preference, "No cilantro in takeaway", listOf("takeaway"), said).getOrThrow()
        now = 2_000L
        val upd = s.update(added.item.id, "No cilantro or onions in takeaway", null, null).getOrThrow()
        assertEquals(added.item, upd.before)
        assertEquals("No cilantro or onions in takeaway", upd.item.content)
        assertEquals("No cilantro in takeaway", upd.item.replaces)
        assertEquals(listOf("takeaway"), upd.item.keywords)
        assertEquals(2_000L, upd.item.updatedAt)
        assertTrue(s.undo(upd.undoToken))
        assertEquals(listOf(added.item), s.items.value)
        assertFalse(s.undo(upd.undoToken)) // a token is invalid once used
        assertEquals("not_found", rejectCode(s.update("nope", "x", null, null)))
    }

    @Test fun forgetThenUndoRestores() {
        val s = store()
        val added = s.add(MemoryKind.fact, "The user lives in Queens", emptyList(), said).getOrThrow()
        val f = s.forget(added.item.id).getOrThrow()
        assertEquals(added.item, f.before)
        assertTrue(s.items.value.isEmpty())
        assertTrue(s.undo(f.undoToken))
        assertEquals(listOf(added.item), s.items.value)
        assertEquals("not_found", rejectCode(s.forget("nope")))
    }

    @Test fun addThenUndoRemoves() {
        val s = store()
        val added = s.add(MemoryKind.fact, "The user lives in Queens", emptyList(), said).getOrThrow()
        assertTrue(s.undo(added.undoToken))
        assertTrue(s.items.value.isEmpty())
        assertFalse(s.undo("unknown"))
    }

    @Test fun undoTokensKeepOnlyLatest50() {
        val s = store()
        val tokens = (1..51).map { s.add(MemoryKind.fact, "fact $it", emptyList(), said).getOrThrow().undoToken }
        assertFalse(s.undo(tokens.first()))
        assertTrue(s.undo(tokens.last()))
    }

    @Test fun approveMakesActive() {
        val s = store()
        val p = s.add(MemoryKind.procedure, "Compare prices before ordering takeaway", emptyList(), said).getOrThrow()
        assertTrue(s.approve(p.item.id))
        assertEquals(MemoryStatus.active, s.items.value.single().status)
        assertFalse(s.approve(p.item.id)) // already in effect
        assertFalse(s.approve("nope"))
        s.setPinned(p.item.id, true)
        assertTrue(s.items.value.single().pinned)
    }

    @Test fun markUsedCountsAndTimestamps() {
        val s = store()
        val a = s.add(MemoryKind.fact, "A", emptyList(), said).getOrThrow().item
        val b = s.add(MemoryKind.fact, "B", emptyList(), said).getOrThrow().item
        now = 5_000L
        s.markUsed(listOf(a.id))
        s.markUsed(listOf(a.id))
        val byId = s.items.value.associateBy { it.id }
        assertEquals(2, byId.getValue(a.id).useCount)
        assertEquals(5_000L, byId.getValue(a.id).lastUsedAt)
        assertEquals(0, byId.getValue(b.id).useCount)
        assertNull(byId.getValue(b.id).lastUsedAt)
    }

    @Test fun everyChangePersists() {
        val p = FakePersistence()
        val s = store(p)
        val a = s.add(MemoryKind.procedure, "procedure", emptyList(), said).getOrThrow()
        assertEquals(1, p.saves)
        s.update(a.item.id, "new procedure", listOf("k"), null).getOrThrow(); assertEquals(2, p.saves)
        s.approve(a.item.id); assertEquals(3, p.saves)
        s.setPinned(a.item.id, true); assertEquals(4, p.saves)
        s.markUsed(listOf(a.item.id)); assertEquals(5, p.saves)
        val f = s.forget(a.item.id).getOrThrow(); assertEquals(6, p.saves)
        s.undo(f.undoToken); assertEquals(7, p.saves)
        s.clearAll(); assertEquals(8, p.saves)
        assertEquals(s.items.value, p.stored)
        // A rejected write is not persisted
        s.add(MemoryKind.fact, "", emptyList(), said)
        assertEquals(8, p.saves)
        // On reopen, it is read back from what was persisted
        val p2 = FakePersistence()
        val s1 = store(p2)
        s1.add(MemoryKind.fact, "A", emptyList(), said)
        assertEquals(p2.stored, store(p2).items.value)
    }

    @Test fun clearAllEmpties() {
        val s = store()
        val a = s.add(MemoryKind.fact, "A", emptyList(), said).getOrThrow()
        s.clearAll()
        assertTrue(s.items.value.isEmpty())
        assertFalse(s.undo(a.undoToken)) // cannot be undone after clearing
    }

    @Test fun updatedProcedureNeedsApprovalAgain() {
        val s = store()
        val p = s.add(MemoryKind.procedure, "Compare prices before ordering takeaway", emptyList(), said).getOrThrow()
        s.approve(p.item.id)
        assertEquals(MemoryStatus.pending, s.update(p.item.id, "Compare three shops before ordering takeaway", null, said).getOrThrow().item.status)
        s.approve(p.item.id)
        val manual = MemorySource(type = "manual", atMs = 3L)
        assertEquals(MemoryStatus.active, s.update(p.item.id, "Compare two shops before ordering takeaway", null, manual).getOrThrow().item.status)
        assertEquals(MemoryStatus.active, s.update(p.item.id, "Compare four shops before ordering takeaway", null, null).getOrThrow().item.status)
    }

    @Test fun updateUndoRefusedAfterLaterChange() {
        val s = store()
        val a = s.add(MemoryKind.fact, "A", emptyList(), said).getOrThrow()
        val first = s.update(a.item.id, "B", null, null).getOrThrow()
        val second = s.update(a.item.id, "C", null, null).getOrThrow()
        assertFalse(s.undo(first.undoToken)) // changed again since, so "C" must not be wiped out
        assertEquals("C", s.items.value.single().content)
        assertTrue(s.undo(second.undoToken))
        assertEquals("B", s.items.value.single().content)
        val third = s.update(a.item.id, "D", null, null).getOrThrow()
        s.forget(a.item.id).getOrThrow()
        assertFalse(s.undo(third.undoToken)) // a forgotten entry is not quietly revived by undoing an update
        assertTrue(s.items.value.isEmpty())
    }

    @Test fun updateUndoKeepsUsageAndPin() {
        val s = store()
        val a = s.add(MemoryKind.fact, "A", emptyList(), said).getOrThrow()
        val upd = s.update(a.item.id, "B", null, null).getOrThrow()
        now = 9_000L
        s.markUsed(listOf(a.item.id))
        s.setPinned(a.item.id, true)
        assertTrue(s.undo(upd.undoToken)) // use counts and pinning do not count as changed again
        val cur = s.items.value.single()
        assertEquals("A", cur.content)
        assertEquals(1, cur.useCount)
        assertEquals(9_000L, cur.lastUsedAt)
        assertTrue(cur.pinned)
    }

    @Test fun unreadableFileNeverOverwrittenAndRetried() {
        var failures = 2
        val p = object : MemoryPersistence {
            var stored = listOf(MemoryItem("old", MemoryKind.fact, "existing memory", emptyList(), said, MemoryStatus.active, createdAt = 0, updatedAt = 0))
            var saves = 0
            override fun load(): List<MemoryItem> { if (failures-- > 0) throw java.security.KeyStoreException("busy"); return stored }
            override fun save(items: List<MemoryItem>) { saves++; stored = items }
        }
        val s = MemoryStore(p, clock = { now }, ids = { "id${++seq}" })
        assertFalse(s.available)
        assertTrue(s.items.value.isEmpty())
        assertEquals("unavailable", rejectCode(s.add(MemoryKind.fact, "new", emptyList(), said))) // the second read failed too
        assertEquals(0, p.saves)
        s.markUsed(listOf("old"))
        assertEquals(0, p.saves)
        // Third read succeeded: the original entries are still there, the new one is appended
        assertTrue(s.add(MemoryKind.fact, "new", emptyList(), said).isSuccess)
        assertTrue(s.available)
        assertEquals(listOf("existing memory", "new"), p.stored.map { it.content })
    }

    @Test fun contentWhitespaceCollapsed() {
        val s = store()
        val a = s.add(MemoryKind.fact, "  The user lives\nin   Queens ", listOf(" home address "), said).getOrThrow()
        assertEquals("The user lives in Queens", a.item.content)
        assertEquals(listOf("home address"), a.item.keywords)
        assertEquals("The user lives in Brooklyn", s.update(a.item.id, "The user lives\t\tin Brooklyn", null, null).getOrThrow().item.content)
    }

    @Test fun replacesNotSetWhenContentUnchanged() {
        val s = store()
        val a = s.add(MemoryKind.fact, "The user lives in Queens", emptyList(), said).getOrThrow()
        assertNull(s.update(a.item.id, "The user lives in Queens", listOf("address"), null).getOrThrow().item.replaces)
        val moved = s.update(a.item.id, "The user lives in Brooklyn", null, null).getOrThrow().item
        assertEquals("The user lives in Queens", moved.replaces)
        assertEquals("The user lives in Queens", s.update(a.item.id, "The user lives in Brooklyn", listOf("home"), null).getOrThrow().item.replaces)
    }

    @Test fun undoTokenKeptWhenPersistFails() {
        val p = FakePersistence()
        val s = store(p)
        val a = s.add(MemoryKind.fact, "A", emptyList(), said).getOrThrow()
        p.failNext = true
        assertTrue(runCatching { s.undo(a.undoToken) }.isFailure)
        assertEquals(1, s.items.value.size)
        assertTrue(s.undo(a.undoToken))
        assertTrue(s.items.value.isEmpty())
    }

    @Test fun duplicateIdsNeverAddUpdateOrDelete() {
        val first = MemoryItem("same", MemoryKind.fact, "A", emptyList(), said, MemoryStatus.active, createdAt = 0, updatedAt = 0)
        val second = first.copy(content = "B")
        val p = FakePersistence(listOf(first, second))
        val s = MemoryStore(p, clock = { now }, ids = { "same" })
        assertEquals("duplicate_id", rejectCode(s.add(MemoryKind.fact, "C", emptyList(), said)))
        assertEquals("duplicate_id", rejectCode(s.update("same", "edited", null, said)))
        assertEquals("duplicate_id", rejectCode(s.forget("same")))
        assertEquals(listOf("A", "B"), s.items.value.map { it.content })
        assertEquals(0, p.saves)
    }
}
