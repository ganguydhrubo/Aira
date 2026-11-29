package com.ganguydhrubo.aira.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PluginSkillsProviderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root get() = File(tmp.root, "plugins")

    private fun plugin(
        id: String,
        skills: String = """[{"name":"lark","path":"skills/lark","display":"Lark notice"}]""",
    ): PluginRecord {
        val dir = File(root, id).apply { mkdirs() }
        File(dir, "manifest.json").writeText(
            """{"schema":1,"id":"$id","name":"$id","version":"1.0.0","kind":"capability","skills":$skills}""",
        )
        return PluginRecord(id, id, "1.0.0", enabled = true, skillNames = listOf("lark"))
    }

    private fun writeSkill(id: String, name: String, text: String) {
        File(root, "$id/skills/$name").mkdirs()
        File(root, "$id/skills/$name/SKILL.md").writeText(text)
    }

    private fun provider(vararg records: PluginRecord) = PluginSkillsProvider({ records.toList() }, root)

    @Test fun onlyEnabledPluginsAreListed() {
        val a = plugin("com.example.a")
        val b = plugin("com.example.b")
        writeSkill("com.example.a", "lark", "---\nname: lark\n---\nA")
        writeSkill("com.example.b", "lark", "---\nname: lark\n---\nB")
        val entries = provider(a, b.copy(enabled = false)).entries()
        assertEquals(listOf("com.example.a/lark"), entries.map { it.name })
        assertEquals("plugin", entries.single().kind)
    }

    @Test fun frontMatterBecomesSearchableMetadata() {
        val p = plugin("com.example.lark")
        writeSkill(
            "com.example.lark", "lark",
            "---\nname: lark\ndisplay: Lark\ndescription: send message\naliases: [fs, lark]\napps: [Lark]\ndomains: [open.larksuite.com]\n---\nBody",
        )
        val info = provider(p).entries().single()
        assertEquals("Lark notice", info.display) // the manifest's display takes priority
        assertEquals("send message", info.description)
        assertEquals(listOf("fs", "lark"), info.aliases)
        assertEquals(listOf("Lark", "open.larksuite.com"), info.terms)
        assertEquals(listOf("SKILL.md"), info.files)
        assertEquals("com.example.lark/lark", info.name)
    }

    @Test fun readReturnsBodyWithoutFrontMatter() {
        val p = plugin("com.example.lark")
        writeSkill("com.example.lark", "lark", "---\nname: lark\n---\nBody content")
        val prov = provider(p)
        val info = prov.entries().single()
        assertEquals("Body content", prov.read(info, "SKILL.md"))
        assertNull(prov.read(info, "references/x.md"))
    }

    @Test fun brokenSkillIsSkippedWithoutDroppingThePlugin() {
        val p = plugin(
            "com.example.lark",
            skills = """[{"name":"missing","path":"skills/missing"},{"name":"blank","path":"skills/blank"},{"name":"ok","path":"skills/ok"}]""",
        )
        File(root, "com.example.lark/skills/blank").mkdirs()
        File(root, "com.example.lark/skills/blank/SKILL.md").writeText("---\nname: blank\n---\n   ")
        writeSkill("com.example.lark", "ok", "---\nname: ok\n---\nOkay")
        assertEquals(listOf("com.example.lark/ok"), provider(p).entries().map { it.name })
    }

    @Test fun skillPathOutsideSkillsIsIgnored() {
        val p = plugin(
            "com.example.lark",
            skills = """[{"name":"lark","path":"skills/../outside"}]""",
        )
        File(tmp.root, "outside").mkdirs()
        File(tmp.root, "outside/SKILL.md").writeText("---\nname: lark\n---\nOutside")
        assertTrue(provider(p).entries().isEmpty())
    }

    @Test fun duplicateSkillNamesAcrossPluginsStayNamespaced() {
        val a = plugin("com.example.a")
        val b = plugin("com.example.b")
        writeSkill("com.example.a", "lark", "---\nname: lark\n---\nA")
        writeSkill("com.example.b", "lark", "---\nname: lark\n---\nB")
        assertEquals(
            listOf("com.example.a/lark", "com.example.b/lark"),
            provider(a, b).entries().map { it.name },
        )
    }
}
