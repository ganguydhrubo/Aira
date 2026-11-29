package com.ganguydhrubo.aira.core.learn.skills

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.ganguydhrubo.aira.core.testing.TOOLS
import com.ganguydhrubo.aira.core.tool.Verb

class SkillRedactorTest {
    @Test fun literalsFromQuotesDigitsAmountsAndCriteria() {
        val lits = SkillRedactor.literals(
            "Send “Mom” the message \"come home for dinner tomorrow\", also transfer $5, order 2024",
            listOf("The chat shows ‘come home for dinner tomorrow’", "The note is “Family group”"),
        )
        assertEquals(setOf("Mom", "come home for dinner tomorrow", "$5", "2024", "Family group"), lits)
        assertTrue(SkillRedactor.literals("open the chat app and look", emptyList()).isEmpty())
        assertFalse("5" in SkillRedactor.literals("buy 5 items", emptyList())) // a single digit does not count
        assertEquals(setOf("Mom"), SkillRedactor.literals("Send “M” and “Mom” one each", emptyList())) // a one-letter value is not replaced
        assertEquals("send <param> a message", SkillRedactor.redact("send Mom a message", setOf("Mom", "M")))
    }

    @Test fun nfkcAndNumberScrub() {
        assertEquals("Order no. <param>, price <param>, open Route66", SkillRedactor.scrubNumbers("Order no. \uFF12\uFF10\uFF12\uFF14\uFF11\uFF10\uFF12\uFF13, price 35 dollars, open Route66", setOf("66")))
        val front = "---\napps: [com.a1b2]\nlearned_from: run-2024\n---\nlearned_from: 2024"
        assertEquals("---\napps: [com.a1b2]\nlearned_from: run-2024\n---\nlearned_from: <\u53C2\u6570>", SkillRedactor.scrubNumbers(front, emptySet()))
        assertEquals("total <param>, phone <param>, serial <param>", SkillRedactor.scrubNumbers("total 1,234 dollars, phone 138 0013 8000, serial ١٣٨٠٠١٣٨٠٠٠", emptySet()))
        assertEquals(setOf("Sam: see you tomorrow", "Sam", "see", "you", "tomorrow", "2024"), SkillRedactor.textLiterals(listOf(" Sam: see you tomorrow ", "2024")))
    }

    @Test fun redactLongestFirstAndWholeDigitRuns() {
        val md = "open ticket 1200, send Mom come home for dinner, item 12"
        val out = SkillRedactor.redact(md, setOf("12", "Mom", "come home", "come home for dinner"))
        assertEquals("open ticket 1200, send <param> <param>, item <param>", out)
    }
}

class SkillValidateTest {
    private val ok = "---\nname: a-b\ndescription: d\n---\n## Entry\nx\n## Steps\nUse `phone_tap`\n## Common mistakes\nx\n## Done when\nx\n## When to stop and hand over\nx"

    @Test fun sharedValidation() {
        assertEquals(null, SkillDrafter.validate(ok, setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("unknown_tool", SkillDrafter.validate(ok, emptySet(), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("invalid_name", SkillDrafter.validate(ok.replace("a-b", "A B"), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("missing_description", SkillDrafter.validate(ok.replace("description: d", "description:"), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("missing_section", SkillDrafter.validate(ok.replace("## Entry", "## Start"), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("sensitive", SkillDrafter.validate(ok.replace("Use `phone_tap`", "payment password is 123456"), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
        assertEquals("too_long", SkillDrafter.validate(ok + "x".repeat(4000), setOf("phone_tap"), TOOLS.nameOf(Verb.RunBundledScript)))
    }
}
