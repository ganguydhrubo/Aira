package com.ganguydhrubo.aira.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConditionOutcomeTest {
    @Test fun parsesCheckedResultAndRejectsUnclearReply() {
        assertEquals(ConditionOutcome.Checked(true, "Found a new message"),
            ConditionOutcome.parse("""{"met":true,"evidence":"Found a new message"}"""))
        assertEquals(ConditionOutcome.Checked(false, null),
            ConditionOutcome.parse("```json\n{\"met\":false}\n```"))
        assertTrue(ConditionOutcome.parse("Nothing for now") is ConditionOutcome.Error)
        assertTrue(ConditionOutcome.parse("""{"met":"false"}""") is ConditionOutcome.Error)
    }

    @Test fun readsObservedValueForNextComparison() {
        assertEquals(ConditionOutcome.Checked(false, "Lowest price on the flight page", "Lowest 620"),
            ConditionOutcome.parse("""{"met":false,"value":"  Lowest 620 ","evidence":"Lowest price on the flight page"}"""))
        assertEquals("620", (ConditionOutcome.parse("""{"met":true,"value":620}""") as ConditionOutcome.Checked).value)
        assertEquals(null, (ConditionOutcome.parse("""{"met":true,"value":null}""") as ConditionOutcome.Checked).value)
        assertEquals(null, (ConditionOutcome.parse("""{"met":true,"value":"  "}""") as ConditionOutcome.Checked).value)
        val long = ConditionOutcome.parse("""{"met":true,"value":"${"x".repeat(200)}"}""") as ConditionOutcome.Checked
        assertEquals(ConditionOutcome.VALUE_MAX, long.value!!.length)
    }

    // evidence that is JSON null counts as missing, not the string "null"
    @Test fun nullEvidenceIsAbsent() {
        assertEquals(ConditionOutcome.Checked(true, null), ConditionOutcome.parse("""{"met":true,"evidence":null}"""))
    }

    // Observed value goes into the plan page and the next prompt: newline and tab collapse into one space, bidi control and other format characters are removed
    @Test fun observedValueIsFlattenedAndStripped() {
        assertEquals("Lowest 620 (incl. tax)", (ConditionOutcome.parse("{\"met\":true,\"value\":\"Lowest\\n620\\t(incl. tax)\"}") as ConditionOutcome.Checked).value)
        assertEquals("620", (ConditionOutcome.parse("{\"met\":true,\"value\":\"\\u202E620\\u200B\"}") as ConditionOutcome.Checked).value)
        assertEquals("Lowest 620 incl. tax", (ConditionOutcome.parse("{\"met\":true,\"value\":\"Lowest\\u3000620\\u2028incl. tax\\u00A0\"}") as ConditionOutcome.Checked).value)
        assertEquals(null, (ConditionOutcome.parse("""{"met":true,"value":{"a":1}}""") as ConditionOutcome.Checked).value)
        assertEquals(null, (ConditionOutcome.parse("""{"met":true,"value":[1]}""") as ConditionOutcome.Checked).value)
    }

    // Truncate by character: an emoji is never cut in half
    @Test fun observedValueIsCutByCharactersNotCodeUnits() {
        val v = (ConditionOutcome.parse("{\"met\":true,\"value\":\"${"😀".repeat(100)}\"}") as ConditionOutcome.Checked).value!!
        assertEquals(ConditionOutcome.VALUE_MAX, v.codePointCount(0, v.length))
        assertFalse(Character.isHighSurrogate(v.last()))
    }
}
