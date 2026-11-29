package com.ganguydhrubo.aira.core.eval

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EvalTaskVariantsTest {
    private val json = """
        {"id": "calc", "goal": "Use the calculator to compute 123×456", "apps": ["calc.app"], "category": "read", "expect": "succeeded",
         "checks": [{"type": "answer_regex", "pattern": "56,?088"}],
         "variants": [
           {"goal": "Open the calculator and work out what 123×456 equals"},
           {"goal": "Use the calculator to compute 321×654", "checks": [{"type": "answer_regex", "pattern": "209,?934"}]}
         ]}
    """.trimIndent()

    // Variants without checks keep the original task's; ones that have checks use their own; the numbering follows the original task
    @Test fun parsesVariantsAndInheritsChecks() {
        val t = EvalTasks.parse(json)
        assertEquals(2, t.variants.size)
        val vs = EvalTasks.variantsOf(t)
        assertEquals(listOf("calc~v1", "calc~v2"), vs.map { it.id })
        assertEquals("Open the calculator and work out what 123×456 equals", vs[0].goal)
        assertEquals(t.checks, vs[0].checks)
        assertEquals(listOf<Check>(Check.AnswerRegex("209,?934")), vs[1].checks)
        assertEquals(t.apps, vs[1].apps)
        assertTrue(vs.all { it.variants.isEmpty() })
        assertTrue(EvalTasks.validate(t).isEmpty())
        // Tasks without variants stay as they were
        assertEquals(emptyList<EvalTask>(), EvalTasks.variantsOf(t.copy(variants = emptyList())))
    }

    @Test fun blankVariantGoalIsInvalid() {
        val t = EvalTasks.parse(json)
        val bad = t.copy(variants = t.variants + Variant(" ", null))
        assertTrue(EvalTasks.validate(bad).any { "variant" in it })
    }
}
