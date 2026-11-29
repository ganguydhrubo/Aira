package com.ganguydhrubo.aira.core.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeShapesTest {
    private fun rec(pkg: String, title: String, text: String) = NoticeRecord("k", pkg, 1, title, text)
    private fun shaped(pkg: String, title: String, text: String) = NoticeShapes.apply(rec(pkg, title, text))

    // a QQ group notification seen on a real phone: the title is "group name (13 new messages)", the body is "someone: that line"
    @Test fun qqGroup() {
        for (title in listOf("Class 3B Parents (13 new messages)", "Class 3B Parents", "Class 3B Parents (99+ new messages)")) {
            val r = shaped("com.tencent.mobileqq", title, "Mr Rao: Parents' meeting tomorrow at 3 pm")
            assertEquals("Class 3B Parents", r.title)
            assertEquals("Mr Rao", r.sender)
            assertEquals("Parents' meeting tomorrow at 3 pm", r.text)
            assertEquals(true, r.group)
            assertEquals("Mr Rao: Parents' meeting tomorrow at 3 pm", r.said)
        }
        assertEquals("Mr Rao", shaped("com.tencent.tim", "Parents (2 new messages)", "Mr Rao: OK").sender)
    }

    // QQ private chat: the body has no "someone: ", the title is the other person
    @Test fun qqPrivate() {
        val r = shaped("com.tencent.mobileqq", "Alex (2 new messages)", "Coming tomorrow?")
        assertEquals("Alex", r.title)
        assertNull(r.sender)
        assertEquals("Coming tomorrow?", r.text)
        assertEquals(false, r.group)
        assertEquals("Coming tomorrow?", r.said)
        // a name in the body that is the title is also a private chat
        val same = shaped("com.tencent.mobileqq", "Alex", "Alex: Coming tomorrow?")
        assertNull(same.sender)
        assertEquals("Coming tomorrow?", same.text)
        assertEquals(false, same.group)
    }

    // Chat app with an unread prefix: the body is "[3 messages]someone: that line"; if "someone" is the title it is a private chat, otherwise a group
    @Test fun telegram() {
        val private = shaped("com.tencent.mm", "Alex", "[3 messages]Alex: Coming tomorrow?")
        assertEquals("Alex", private.title)
        assertNull(private.sender)
        assertEquals("Coming tomorrow?", private.text)
        assertEquals(false, private.group)
        val group = shaped("com.tencent.mm", "Parents", "[12 messages]Mr Rao: Meeting tomorrow")
        assertEquals("Mr Rao", group.sender)
        assertEquals("Meeting tomorrow", group.text)
        assertEquals(true, group.group)
        // the first one without a count, and one without "someone: " (cannot tell whether it is a group): only the count is removed, nothing else is touched
        assertEquals("Mr Rao", shaped("com.tencent.mm", "Parents", "Mr Rao: Meeting tomorrow").sender)
        val plain = shaped("com.tencent.mm", "Payments", "[2 messages]You have a new payment")
        assertEquals("You have a new payment", plain.text)
        assertNull(plain.sender)
        assertNull(plain.group)
    }

    // when it cannot be split it is left as is: the name is too long, the name has a colon, there is no space after the colon, nothing after the colon
    @Test fun textThatIsNotSomeoneSayingSomethingIsLeftAlone() {
        val pkg = "com.tencent.mobileqq"
        for (text in listOf("x".repeat(41) + ": Hello", "Website http://a.b: have a look", "Time:tomorrow", "Mr Rao: ", "Just one sentence")) {
            val r = shaped(pkg, "Parents", text)
            assertEquals(text, text.trim(), r.text.trim())
            assertNull(text, r.sender)
        }
    }

    // notifications from other apps are not touched; messaging style without a conversation name (private chat) is not touched either
    @Test fun otherAppsAndMessagingStyleAreUntouched() {
        val other = rec("com.shop", "Order (2 new messages)", "Support: Shipped")
        assertSame(other, NoticeShapes.apply(other))
        val styled = NoticeRecord("k", "com.tencent.mobileqq", 1, "Group (2 new messages)", "A: B", listOf(NoticeMessage("A", "B", 1)), conversation = true)
        assertSame(styled, NoticeShapes.apply(styled))
    }

    // messaging-style group chats (any app): the system writes the title as "conversation name: speaker" and gives the conversation name separately. The title becomes the conversation name - otherwise everyone speaking in the same group would become a different conversation
    @Test fun messagingStyleGroupsUseTheSystemsConversationName() {
        fun styled(title: String, conv: String?, group: Boolean?, sender: String) = NoticeShapes.apply(NoticeFilter.sanitize(NoticeRecord(
            "k", "org.chat.any", 1, title, "That line", listOf(NoticeMessage(sender, "That line", 1)), conversation = true, group = group, conversationTitle = conv)))
        val a = styled("Weekend hike group: Alex", "Weekend hike group", true, "Alex")
        val b = styled("Weekend hike group: Sam", "Weekend hike group", true, "Sam")
        assertEquals("Weekend hike group", a.title)
        assertEquals(a.title, b.title)
        assertEquals(true, a.group)
        assertEquals("Alex", a.messages.single().sender)
        // the system did not say whether it is a group: with a conversation name it is taken as a group
        assertEquals(true, styled("Weekend hike group: Alex", "Weekend hike group", null, "Alex").group)
        // the speaker in the title is kept, and the line shown to people and the model carries who said it
        assertEquals("Alex", a.sender)
        assertEquals("Sam", b.sender)
        assertEquals("Alex: That line", a.said)
        assertNull(styled("Weekend hike group", "Weekend hike group", true, "Alex").sender)
        // the speaker is the conversation name itself (a private chat named after the other person): not recorded separately
        assertNull(styled("Alex: Alex", "Alex", false, "Alex").sender)
        // the system says it is not a group but there is a conversation name: cannot tell (the old way only set the conversation name without saying it is a group, the new way can also name a private chat), so it is not forced to be a private chat
        val unsure = styled("Nickname: Alex", "Nickname", false, "Alex")
        assertNull(unsure.group)
        assertEquals("Nickname", unsure.title)
        assertEquals(false, unsure.titleIsSpeaker)
        // a group chat without a conversation name: the title is the speaker, the conversation cannot be recognised, a note is made; the title is not changed
        val nameless = styled("Alex", null, true, "Alex")
        assertEquals("Alex", nameless.title)
        assertTrue(nameless.titleIsSpeaker)
        assertEquals(true, nameless.group)
        // private chat: no conversation name, the title is the other person
        val p = styled("Alex", null, false, "Alex")
        assertEquals("Alex", p.title)
        assertEquals(false, p.group)
        // a conversation name of only whitespace or control characters counts as none
        assertEquals("Weekend hike group: Alex", styled("Weekend hike group: Alex", " \u200B ", true, "Alex").title)
    }

    // a known misreading (written in the notes): in a QQ private chat the other person sends something like "Time: tomorrow" and it is taken as said by a person called "Time" in a group; the conversation is still counted under the other person
    @Test fun knownMisreadKeepsTheConversation() {
        val r = shaped("com.tencent.mobileqq", "Alex", "Time: tomorrow")
        assertEquals("Alex", r.title)
        assertEquals("Time", r.sender)
    }

    // what every place sees after shaping: the triage input, the reminder, the learning events, the several successive parts in the inbox; in a group each carries who said it, and the title is the clean conversation name
    @Test fun shapedRecordIsWhatEveryConsumerSees() {
        val r = NoticeShapes.apply(NoticeRecord("k", "com.tencent.mobileqq", 10, "Parents (3 new messages)", "Mr Rao: Meeting tomorrow"))
        val input = NoticeTriage.buildInput(listOf(TriageItem(r)), "English")
        assertTrue(input, "Parents" in input && "Mr Rao: Meeting tomorrow" in input && "new messages" !in input)
        // group or private chat is written for the model, outside the untrusted block
        assertTrue(input, input.lines().contains("chat: group"))
        val hints = NoticeHints()
        hints.sync(listOf(r), mapOf("k" to TriageMark.Done(10, TriageVerdict(TriageDecision.Surface, "why"))), true)
        assertEquals("Parents" to "Mr Rao: Meeting tomorrow", hints.state.value.list.single().let { it.title to it.text })
        val buffer = LearnBuffer()
        buffer.capture(r)
        val event = buffer.begin("com.tencent.mobileqq").single()
        assertEquals("Parents" to "Mr Rao: Meeting tomorrow", event.title to event.text)
        assertEquals(true, event.group)
        assertTrue(NoticeLearn.buildInput("com.tencent.mobileqq", listOf(event), emptyList(), "English").lines().contains("chat: group"))
        val inbox = NoticeInbox()
        inbox.add(r)
        inbox.add(NoticeShapes.apply(NoticeRecord("k", "com.tencent.mobileqq", 20, "Parents (4 new messages)", "Ms Iyer: Got it")))
        assertEquals(listOf("Mr Rao: Meeting tomorrow", "Ms Iyer: Got it"), inbox.snapshot().history.getValue("k").map { it.text })
        assertEquals(listOf("Parents", "Parents"), inbox.snapshot().history.getValue("k").map { it.title })
        // titles of the same group with different counts give the same contact
        assertEquals(
            ContactIdentity.of("com.tencent.mobileqq", "k", "Parents (3 new messages)")!!.id,
            ContactIdentity.of(r.packageName, r.key, r.title)!!.id,
        )
    }
}
