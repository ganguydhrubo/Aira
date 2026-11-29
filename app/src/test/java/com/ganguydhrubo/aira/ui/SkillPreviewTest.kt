package com.ganguydhrubo.aira.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import com.ganguydhrubo.aira.skills.ui.readingSections
import com.ganguydhrubo.aira.skills.ui.skillPreviewBody

class SkillPreviewTest {
    @Test fun railSkillDisplaysItsMarkdownBodyWithoutTheFileHeader() {
        val body = "## Entry\n- Use `phone_launch_app` to open the railway app <parameters>.\n\n## Steps\n1. Pick the **departure date**."
        val document = "\uFEFF---\nname: train-fare\ndisplay: Look up trains\n---\n$body".replace("\n", "\r\n")
        assertEquals(body, skillPreviewBody(document))
        val blocks = MarkdownModel.parse(skillPreviewBody(document))
        assertEquals(listOf("Entry", "Steps"), blocks.filterIsInstance<MdBlock.Heading>().map { it.text.text })
        assertEquals(listOf(null, 1), blocks.filterIsInstance<MdBlock.ListBlock>().map { it.start })
    }

    @Test fun sectionLayoutKeepsPreambleNestedHeadingsAndFencedText() {
        val blocks = MarkdownModel.parse("Intro\n\n## Steps\n3. Start from step three\n\n### Extra\n\n```md\n## Example title\n```\n\n## Done")
        val sections = readingSections(blocks)
        assertEquals(listOf(null, "Steps", "Done"), sections.map { it.title?.text?.text })
        assertEquals(3, (sections[1].blocks.first() as MdBlock.ListBlock).start)
        assertEquals(blocks, sections.flatMap { listOfNotNull(it.title) + it.blocks })
    }

    @Test fun plainMarkdownAndIncompleteFilesDoNotLoseText() {
        for (text in listOf("---\nPlain paragraph\n---\nEnding", "---\nname: train-fare", "Plain paragraph", "---\nname: train-fare\n---")) {
            assertEquals(text, skillPreviewBody(text))
        }
    }
}
