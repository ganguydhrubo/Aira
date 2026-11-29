package com.ganguydhrubo.aira.core.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactIdentityTest {
    private val pkg = "com.chat"
    private fun id(key: String, title: String, s: ContactIdStrategy) = ContactIdentity.of(pkg, key, title, s)!!.id

    // now only the conversation name counts: the notification key is not one per conversation (some apps' notification ids keep increasing), so the same group with a new key is still the same contact
    @Test fun defaultLooksAtTheConversationNameOnly() {
        assertEquals(ContactIdStrategy.Title, LearnTuning.CONTACT_ID)
        val ids = (512..521).map { ContactIdentity.of(pkg, "0|com.chat|$it|null|10234", "Class 3B Parents(${it - 500} new messages)")!!.id }
        assertEquals(1, ids.toSet().size)
        assertTrue(ids.first().startsWith("t"))
        // different conversations and different apps can still be told apart
        assertNotEquals(ids.first(), ContactIdentity.of(pkg, "0|com.chat|512|null|10234", "Class 3C Parents")!!.id)
        assertNotEquals(ids.first(), ContactIdentity.of("com.other", "0|com.chat|512|null|10234", "Class 3B Parents")!!.id)
    }

    // the identity and the display name come from the same string: a stored contact has only the display name, and the identity worked out from it must match the one from a new notification (also for very long names)
    @Test fun aStoredNameGivesTheSameIdentityAsTheLiveTitle() {
        for (title in listOf("Class 3B Parents", "Class 3B Parents(12 new messages)", "Class 3B Parents(99+ new messages)", "  Alice\u0000  Bob  ", "LongGroupName".repeat(30), "x".repeat(300) + "(3 new messages)")) {
            val live = ContactIdentity.of(pkg, "k1", title)!!
            val stored = ContactIdentity.conversationName(title)
            assertTrue(title, stored.length <= LearnTuning.CONTACT_NAME_MAX)
            assertEquals(title, live.id, ContactIdentity.ofStored(pkg, stored))
            assertEquals(title, live.id, ContactIdentity.ofStored(pkg, live.name!!))
        }
        // with the old algorithm only the display name cannot be worked out
        assertNull(ContactIdentity.ofStored(pkg, "Alice", ContactIdStrategy.KeyAndTitle))
    }

    // seen on a real phone: the number in brackets at the end of the conversation name changes ("Group (1,234)" becomes "Group (1,236)" a moment later). It is not looked at when recognising the conversation; it stays in the display name
    @Test fun aTrailingBracketedNumberDoesNotSplitTheConversation() {
        val s = ContactIdStrategy.Title
        val ids = listOf("Weekend hike group(1,234)", "Weekend hike group(1,236)", "Weekend hike group (987)", "Weekend hike group(99+)", "Weekend hike group").map { id("k", it, s) }
        assertEquals(1, ids.toSet().size)
        assertEquals("Weekend hike group(1,234)", ContactIdentity.displayName("Weekend hike group(1,234)"))
        // also recognised the same when the name plus that number only just goes over the display-name limit (the bracket is cut in half)
        val long = "g".repeat(LearnTuning.CONTACT_NAME_MAX - 4)
        assertEquals(id("k", long, s), id("k", "$long(1,234)", s))
        assertEquals(id("k", long, s), id("k", "$long(1,301)", s))
        // a name that is itself longer than the limit: only the first part is looked at, whether or not a number follows
        val longer = "g".repeat(LearnTuning.CONTACT_NAME_MAX + 10)
        assertEquals(id("k", longer, s), id("k", "$longer(7)", s))
        // the one worked out from the stored display name (with the number) is the same too
        assertEquals(ids.first(), ContactIdentity.ofStored(pkg, "Weekend hike group(1,236)"))
        // brackets that are not at the end, or not purely a number, are still part of the name
        for (title in listOf("Weekend hike group(issue 3)", "(3)Weekend hike group", "Weekend hike group(3)team two")) assertNotEquals(title, ids.first(), id("k", title, s))
        // nothing left after removal: the identity cannot be worked out
        assertNull(ContactIdentity.of(pkg, "k", "(12)", s))
    }

    // the old algorithm (key + title) is kept as it was: ids worked out with it still exist in the "do not record" list and must be recognised
    @Test fun theOldKeyAndTitleIdsAreStillComputedTheSameWay() {
        val old = ContactIdStrategy.KeyAndTitle
        assertEquals("b" + NoticeDedup.idOf("contact\u0000com.chat\u0000k1\n" + TopicPool.normalize("Class 3B Parents")), id("k1", "Class 3B Parents(2 new messages)", old))
        // the old one did not recognise a form like "99+": by the old algorithm it is still part of the name
        assertNotEquals(id("k1", "Class 3B Parents", old), id("k1", "Class 3B Parents(99+ new messages)", old))
        assertNotEquals(id("k1", "Alice", old), id("k2", "Alice", old))
    }

    @Test fun keyStrategyIgnoresTheTitle() {
        val s = ContactIdStrategy.Key
        // the same key with a changed title: still the same contact, the display name uses the new one
        assertEquals(id("k1", "Alice", s), id("k1", "Alice 🌸", s))
        assertEquals("Alice 🌸", ContactIdentity.of(pkg, "k1", "Alice 🌸", s)!!.name)
        // a different key with the same title: a different contact (a stranger changing to the same nickname does not get in)
        assertNotEquals(id("k1", "Mum", s), id("k2", "Mum", s))
        // an empty title still has an identity, it just cannot give a display name
        assertNull(ContactIdentity.of(pkg, "k1", "  ", s)!!.name)
    }

    @Test fun titleStrategyIgnoresTheKey() {
        val s = ContactIdStrategy.Title
        assertEquals(id("k1", "Alice", s), id("k2", "ALICE ", s))
        assertNotEquals(id("k1", "Alice", s), id("k1", "Bob", s))
        assertNull(ContactIdentity.of(pkg, "k1", " ", s))
    }

    @Test fun keyAndTitleNeedsBoth() {
        val s = ContactIdStrategy.KeyAndTitle
        assertEquals(id("k1", "Alice", s), id("k1", "Alice", s))
        assertNotEquals(id("k1", "Alice", s), id("k1", "Bob", s))
        assertNotEquals(id("k1", "Alice", s), id("k2", "Alice", s))
        assertNull(ContactIdentity.of(pkg, "k1", "", s))
    }

    @Test fun idsAreHashesPrefixedByStrategyAndScopedToTheApp() {
        val ids = ContactIdStrategy.entries.map { id("k1", "Alice", it) }
        assertEquals(3, ids.toSet().size)
        ids.forEach { assertFalse(it.contains("Alice") || it.contains("k1")) }
        assertTrue(ids[0].startsWith("k") && ids[1].startsWith("t") && ids[2].startsWith("b"))
        assertNotEquals(id("k1", "Alice", ContactIdStrategy.Title), ContactIdentity.of("com.other", "k1", "Alice", ContactIdStrategy.Title)!!.id)
    }

    @Test fun displayNameIsCleanedCappedAndFiltered() {
        assertEquals("Alice Bob", ContactIdentity.displayName(" Alice\u0000‮  Bob "))
        assertEquals(LearnTuning.CONTACT_NAME_MAX, ContactIdentity.displayName("x".repeat(100))!!.length)
        assertNull(ContactIdentity.displayName(" "))
        assertNull(ContactIdentity.displayName("Verification code 482913"))
        assertNull(ContactIdentity.displayName("Login code: 4829"))
    }

    // a sender whose title is a phone number, a push with an order number or a URL: not stored as a name (the same two checks as for new topic names); the identity can still be worked out
    @Test fun displayNameIsNotAPhoneNumberAnOrderNumberOrAUrl() {
        assertNull(ContactIdentity.displayName("13812345678"))
        assertNull(ContactIdentity.displayName("+86 138-1234-5678".replace("-", "")))
        assertNull(ContactIdentity.displayName("١٣٨١٢٣٤٥٦٧٨")) // digits of another script are the same
        assertNull(ContactIdentity.displayName("Order 2026111012345 shipped"))
        assertNull(ContactIdentity.displayName("Coupon example.com/x"))
        assertNull(ContactIdentity.displayName("https://t.cn/abc"))
        // short numbers and ordinary names are fine
        assertEquals("10086", ContactIdentity.displayName("10086"))
        assertEquals("Class 3B Parents", ContactIdentity.displayName("Class 3B Parents"))
        assertEquals("Node.js chat", ContactIdentity.displayName("Node.js chat"))
        val id = ContactIdentity.of(pkg, "k1", "13812345678", ContactIdStrategy.KeyAndTitle)!!
        assertNull(id.name)
    }

    // seen on a real phone: QQ writes the unread count after the title ("Group (2 new messages)"). If it is not removed, every extra message makes the same conversation a different contact,
    // days never build up, and a deleted one comes back in a different form
    @Test fun unreadCountSuffixIsNotPartOfTheIdentityOrTheName() {
        val s = ContactIdStrategy.KeyAndTitle
        val base = ContactIdentity.of(pkg, "k1", "Class 3B Parents", s)!!
        for (title in listOf("Class 3B Parents(2 new messages)", "Class 3B Parents (12 new messages)", "Class 3B Parents (3 new messages)")) {
            val v = ContactIdentity.of(pkg, "k1", title, s)!!
            assertEquals(title, base.id, v.id)
            assertEquals(title, "Class 3B Parents", v.name)
        }
        // the form for larger counts ("99+"): the current algorithm recognises it too
        for (title in listOf("Class 3B Parents(99+ new messages)", "Class 3B Parents (99+ new messages)")) {
            assertEquals(title, id("k1", "Class 3B Parents", ContactIdStrategy.Title), id("k7", title, ContactIdStrategy.Title))
            assertEquals(title, "Class 3B Parents", ContactIdentity.displayName(title))
        }
        assertEquals(id("k9", "Alice", ContactIdStrategy.Title), id("k1", "Alice(5 new messages)", ContactIdStrategy.Title))
        // only this one form at the end is removed: brackets and numbers that are already part of the name stay
        for (title in listOf("Project group(2)", "(2 new messages)notice", "Book club(issue 3)", "3 new messages")) {
            assertNotEquals(title, base.id, ContactIdentity.of(pkg, "k1", title, s)!!.id)
            assertEquals(title, ContactIdentity.displayName(title))
        }
        // nothing left after removal: no name, and the identity by title cannot be worked out either
        assertNull(ContactIdentity.displayName("(2 new messages)"))
        assertNull(ContactIdentity.of(pkg, "k1", "(2 new messages)", s))
    }
}
