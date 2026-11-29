package com.ganguydhrubo.aira.ui

import com.ganguydhrubo.aira.core.assembly.knownTools
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.i18n.ResFileTexts
import com.ganguydhrubo.aira.i18n.UiText
import com.ganguydhrubo.aira.i18n.tr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ToolLabelsTest {
    @get:Rule val texts = PlainTexts()

    /** Every tool that declares a label has UI text, and it matches the declaration exactly; the other languages have their own copy. */
    @Test
    fun everyDeclaredLabelIsLocalized() {
        val tools = knownTools()
        val labels = ToolLabels(tools)
        val declared = tools.names.mapNotNull { n -> tools[n]?.label?.let { n to it } }
        assertTrue(declared.size > 40)
        for ((name, label) in declared) {
            assertTrue("$name: $label", label in ToolLabels.TOOL_LABELS)
            // the declared label is shown through its UI text
            assertEquals(name, tr(ToolLabels.TOOL_LABELS.getValue(label)), labels.label(name))
        }
        UiText.source = ResFileTexts.english
        assertEquals("Tap", labels.label("tap"))
        assertEquals("Open web page", labels.label("browser_navigate"))
        assertEquals("Browse device files", labels.label("list_device_files"))
        assertEquals("Copy device file", labels.label("copy_device_file"))
    }

    /** A tool without a declared label looks up its UI text by tool name; only when none is found is the tool name itself shown. */
    @Test
    fun toolWithoutDeclaredLabelIsLocalizedByName() {
        val labels = ToolLabels(knownTools())
        assertEquals("unknown_tool_name", labels.label("unknown_tool_name"))
    }
}
