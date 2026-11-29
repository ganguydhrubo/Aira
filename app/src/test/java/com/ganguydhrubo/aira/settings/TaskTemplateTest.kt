package com.ganguydhrubo.aira.settings

import org.junit.Assert.*
import org.junit.Test

class TaskTemplateTest {
    @Test fun repeatedNamesShareOneValueInFirstAppearanceOrder() {
        val prompt = "Check {{ contact }} messages in {{range}}, reply to {{contact}}."
        assertEquals(listOf("contact", "range"), TaskTemplate.fields(prompt))
        assertEquals("Check Tom messages in today, reply to Tom.", TaskTemplate.render(prompt,
            mapOf("contact" to " Tom ", "range" to "today")))
    }

    @Test fun missingOrBlankValuesCannotProduceADraft() {
        assertNull(TaskTemplate.render("{{target}}: {{content}}", mapOf("target" to "classmate")))
        assertNull(TaskTemplate.render("{{target}}: {{content}}", mapOf("target" to "classmate", "content" to " \n ")))
    }

    @Test fun valuesAreLiteralAndNeverRecursivelyExpanded() {
        val value = "First line\n{{other}} \\$1 \\path"
        assertEquals(value + " / done", TaskTemplate.render("{{content}} / {{other}}",
            mapOf("content" to value, "other" to "done")))
    }

    @Test fun ordinaryTextAndInvalidMarkersRemainLiteral() {
        val text = "JSON: {\"a\":1}; {{}}; {{  }}; {{unclosed; {{cross\nline}}"
        assertTrue(TaskTemplate.fields(text).isEmpty())
        assertEquals(text, TaskTemplate.render(text, emptyMap()))
    }

    @Test fun limitsBoundTheFormAndRequireValidNames() {
        val prompt = (1..TaskTemplate.MAX_FIELDS + 1).joinToString { "{{field$it}}" }
        assertNull(TaskTemplate.render(prompt, (1..13).associate { "field$it" to "v" }))
        assertTrue(TaskTemplate.validName("contact"))
        assertFalse(TaskTemplate.validName(" "))
        assertFalse(TaskTemplate.validName("name\ncontent"))
        assertFalse(TaskTemplate.validName("{name}"))
        assertFalse(TaskTemplate.validName("n".repeat(41)))
    }
}
