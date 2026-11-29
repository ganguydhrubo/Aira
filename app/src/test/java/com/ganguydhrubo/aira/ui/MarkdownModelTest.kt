package com.ganguydhrubo.aira.ui

import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownModelTest {
    private fun para(md: String) = (MarkdownModel.parse(md).single() as MdBlock.Para).text

    @Test
    fun inlineStyles() {
        val t = para("a **bold** *slant* ~~gone~~ `code` b")
        assertEquals("a bold slant gone code b", t.text)
        fun styleOf(word: String) = t.spanStyles.single { t.text.substring(it.start, it.end) == word }.item
        assertEquals(FontWeight.SemiBold, styleOf("bold").fontWeight)
        assertEquals(FontStyle.Italic, styleOf("slant").fontStyle)
        assertEquals(TextDecoration.LineThrough, styleOf("gone").textDecoration)
        assertEquals(FontFamily.Monospace, styleOf("code").fontFamily)
    }

    @Test
    fun linksOnlyForOpenableSchemes() {
        val t = para("[site](https://example.com) and [script](javascript:alert(1))")
        assertEquals("site and script", t.text)
        val links = t.getLinkAnnotations(0, t.length)
        assertEquals(1, links.size)
        assertEquals("https://example.com", (links.single().item as LinkAnnotation.Url).url)
        assertEquals("site", t.text.substring(links.single().start, links.single().end))
    }

    @Test
    fun lineBreaksKept() {
        assertEquals("line one\nline two\nline three", para("line one\nline two  \nline three").text)
    }

    @Test
    fun headingsCodeQuoteRule() {
        val b = MarkdownModel.parse("# Title\n\n## Subtitle\n\n```kotlin\nval x = 1\n```\n\n> Quote\n\n---\n")
        assertEquals(MdBlock.Heading::class, b[0]::class)
        assertEquals(1, (b[0] as MdBlock.Heading).level)
        assertEquals(2, (b[1] as MdBlock.Heading).level)
        assertEquals(MdBlock.Code("kotlin", "val x = 1"), b[2])
        assertEquals("Quote", ((b[3] as MdBlock.Quote).blocks.single() as MdBlock.Para).text.text)
        assertEquals(MdBlock.Rule, b[4])
    }

    @Test
    fun codeBlockLanguageTag() {
        val fenced = MarkdownModel.parse("```bash -e\necho hi\n```").single() as MdBlock.Code
        assertEquals("bash -e", fenced.info)
        assertEquals("bash", fenced.language)

        val plain = MarkdownModel.parse("```\n{\"ok\": true}\n```").single() as MdBlock.Code
        assertEquals("", plain.info)
        assertEquals("", plain.language)

        val indented = MarkdownModel.parse("    val a = 1").single() as MdBlock.Code
        assertEquals("", indented.language)
    }

    @Test
    fun nestedLists() {
        val l = MarkdownModel.parse("1. One\n   - Alpha\n   - Beta\n2. Two\n").single() as MdBlock.ListBlock
        assertEquals(1, l.start)
        assertTrue(l.tight)
        assertEquals(2, l.items.size)
        val inner = l.items[0][1] as MdBlock.ListBlock
        assertNull(inner.start)
        assertEquals(listOf("Alpha", "Beta"), inner.items.map { (it.single() as MdBlock.Para).text.text })
        assertEquals(3, (MarkdownModel.parse("3. Three\n4. Four").single() as MdBlock.ListBlock).start)
    }

    @Test
    fun tableRowsPaddedToHeader() {
        val t = MarkdownModel.parse("| Name | Price |\n|---|---|\n| **Apple** | 5 |\n| Pear |\n").single() as MdBlock.Table
        assertEquals(listOf("Name", "Price"), t.header.map { it.text })
        assertEquals(listOf(listOf("Apple", "5"), listOf("Pear", "")), t.rows.map { r -> r.map { it.text } })
    }

    /** Output cut off halfway while streaming, or badly formed, still gives a result and never throws. */
    @Test
    fun partialAndMalformedInputNeverThrows() {
        val code = MarkdownModel.parse("Look here:\n```py\nprint(1)").last() as MdBlock.Code
        assertEquals("print(1)", code.code)
        assertEquals("**unfinished", para("**unfinished").text)
        assertEquals("| a | b |\n|--", para("| a | b |\n|--").text)
        assertEquals(emptyList<MdBlock>(), MarkdownModel.parse(""))
        val deep = MarkdownModel.parse(">".repeat(500) + " deep")
        assertTrue(deep.isNotEmpty())
        MarkdownModel.parse("[x](  \n ![](<) <div> \u0000 ` `` *_*_ \\")
    }

    @Test
    fun streamingPreviewFormatsUnclosedInlineSyntax() {
        val bold = (MarkdownModel.parseStreaming("Say **point").single() as MdBlock.Para).text
        assertEquals("Say point", bold.text)
        assertEquals(FontWeight.SemiBold, bold.spanStyles.single().item.fontWeight)
        assertEquals("Say", (MarkdownModel.parseStreaming("Say **").single() as MdBlock.Para).text.text)

        val code = (MarkdownModel.parseStreaming("Use `command").single() as MdBlock.Para).text
        assertEquals("Use command", code.text)
        assertEquals(FontFamily.Monospace, code.spanStyles.single().item.fontFamily)

        val strike = (MarkdownModel.parseStreaming("~~old text").single() as MdBlock.Para).text
        assertEquals("old text", strike.text)
        assertEquals(TextDecoration.LineThrough, strike.spanStyles.single().item.textDecoration)
    }

    @Test
    fun streamingPreviewHidesIncompleteLinksAndKeepsBlockLayout() {
        val link = (MarkdownModel.parseStreaming("See [site](https://exam").single() as MdBlock.Para).text
        assertEquals("See site", link.text)
        assertTrue(link.getLinkAnnotations(0, link.length).isEmpty())
        assertEquals("See site", (MarkdownModel.parseStreaming("See [site").single() as MdBlock.Para).text.text)

        val heading = MarkdownModel.parseStreaming("# Title\n\n- List item")
        assertTrue(heading[0] is MdBlock.Heading)
        assertTrue(heading[1] is MdBlock.ListBlock)
        assertEquals(MdBlock.Code("kotlin", "val x = 1"), MarkdownModel.parseStreaming("```kotlin\nval x = 1").single())
        assertEquals(MdBlock.Code("", "[x](https://unfinished"), MarkdownModel.parseStreaming("```\n[x](https://unfinished").single())

        val pendingTable = (MarkdownModel.parseStreaming("| Name | Price |\n|---").single() as MdBlock.Para).text
        assertEquals("Name · Price", pendingTable.text)
        assertTrue(MarkdownModel.parseStreaming("| Name | Price |\n|---|---|\n| Apple | 5 |").single() is MdBlock.Table)
    }

    @Test
    fun workspaceRefsExtractsImageAndLink() {
        assertEquals(
            listOf("/workspace/a.png", "/workspace/b.csv"),
            MarkdownModel.workspaceRefs("See ![img](/workspace/a.png) and [report](/workspace/b.csv)"),
        )
    }

    @Test
    fun workspaceRefsIgnoresBareTextAndHttp() {
        assertEquals(emptyList<String>(), MarkdownModel.workspaceRefs("File is in /workspace/c , external link https://x.com/a.png"))
    }

    @Test
    fun workspaceRefsDeduplicates() {
        assertEquals(listOf("/workspace/a.png"), MarkdownModel.workspaceRefs("![x](/workspace/a.png) ![y](/workspace/a.png)"))
    }

    @Test
    fun workspaceRefsDecodesPercentEscapes() {
        assertEquals(
            listOf("/workspace/my report.csv", "/workspace/résumé.png"),
            MarkdownModel.workspaceRefs("[a](/workspace/my%20report.csv) ![img](/workspace/r%C3%A9sum%C3%A9.png)"),
        )
        // The same file once encoded and once written bare: after decoding only one card remains
        assertEquals(
            listOf("/workspace/a b.png"),
            MarkdownModel.workspaceRefs("![x](/workspace/a%20b.png) ![y](</workspace/a b.png>)"),
        )
    }

    @Test
    fun workspaceRefsKeepsLiteralPlusAndInvalidEscape() {
        assertEquals(
            listOf("/workspace/a+b.png", "/workspace/100%.csv"),
            MarkdownModel.workspaceRefs("[a](/workspace/a+b.png) [b](</workspace/100%.csv>)"),
        )
    }
}
