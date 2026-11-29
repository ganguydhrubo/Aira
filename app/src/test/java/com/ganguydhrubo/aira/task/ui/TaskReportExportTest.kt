package com.ganguydhrubo.aira.task.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import com.ganguydhrubo.aira.settings.ui.models.use

class TaskReportExportTest {
    private val report = TaskReport(TimelineHeader("Query <ticket> & time", emptyList(), "Done", verdict = "", duration = "2 min", modelCalls = 1),
        "## Result\n\n**Lowest fare: **¥302 **Normal bold**\n\n| Train | Fare |\n| --- | --- |\n| G6042 | ¥302 |\n\n- English item\n- Second item\n\n[Source](https://example.com/?a=1&b=2)\n\n```\na < b && c\nline2\n```", emptyList())

    @Test fun markdownAndPlainTextKeepFullAnswerAndUnicode() {
        val md = ByteArrayOutputStream().also { TaskReportExport.write(report, TaskReportExport.Format.Markdown, it) }.toString("UTF-8")
        assertTrue(md.contains("| **G6042** | **¥302** |"))
        assertTrue(md.contains("**Lowest fare:** **¥302**"))
        assertTrue(md.contains("**Normal bold**"))
        val txt = ByteArrayOutputStream().also { TaskReportExport.write(report, TaskReportExport.Format.Text, it) }.toString("UTF-8")
        assertTrue(txt.contains("G6042\t¥302"))
        assertTrue(txt.contains("English item")); assertFalse(txt.contains("**"))
        assertTrue(txt.contains("a < b && c\nline2"))
    }

    @Test fun docxContainsValidPackageUnicodeStylesListsAndTables() {
        val bytes = ByteArrayOutputStream().also { TaskReportExport.write(report, TaskReportExport.Format.Word, it) }.toByteArray()
        val parts = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; parts[entry.name] = zip.readBytes() }
        }
        assertEquals(setOf("[Content_Types].xml", "_rels/.rels", "word/document.xml", "word/styles.xml", "word/_rels/document.xml.rels"), parts.keys)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        parts.forEach { (_, bytes) -> factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes)) }
        val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(parts.getValue("word/document.xml")))
        val text = document.documentElement.textContent
        assertTrue(text.contains("Query <ticket> & time"))
        assertTrue(text.contains("English item")); assertTrue(text.contains("https://example.com/?a=1&b=2"))
        val ns = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        assertEquals(1, document.getElementsByTagNameNS(ns, "tbl").length)
        assertTrue(document.getElementsByTagNameNS(ns, "b").length > 0)
        assertTrue(document.getElementsByTagNameNS(ns, "br").length > 0)
    }
    @Test fun copiedPlainTextKeepsHeaderAndAnswerWithoutMarkup() {
        val text = TaskReportExport.text(report)
        assertTrue(text.startsWith("Query <ticket> & time"))
        assertTrue(text.contains("Done · 2 min"))
        assertTrue(text.contains("G6042"))
        assertTrue(text.contains("English item"))
        assertFalse(text.contains("**"))
        assertFalse(text.contains("## "))
    }

    @Test fun literalMarkdownInsideCodeIsNeverRewritten() {
        val source = "`**As is: **`\n\n```text\n**As is: **\n```"
        assertEquals(source, TaskReportExport.displayMarkdown(source))
    }

    @Test fun requestedFactsAreEmphasizedWithoutChangingLinksOrExistingBold() {
        val source = "**Conclusion:**Best G6042, 2026-11-12 18:18, ¥302 [link](https://example.com/18:18)"
        val display = TaskReportExport.displayMarkdown(source, "Find the cheapest train ticket and tell me the departure time")
        assertTrue(display.contains("**Conclusion:** Best **G6042**"))
        assertTrue(display.contains("**2026-11-12** **18:18**, **¥302**"))
        assertTrue(display.contains("https://example.com/18:18"))
        assertFalse(display.contains("****"))
    }

}
