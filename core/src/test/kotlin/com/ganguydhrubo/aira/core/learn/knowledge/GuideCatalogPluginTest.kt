package com.ganguydhrubo.aira.core.learn.knowledge

import com.ganguydhrubo.aira.core.learn.skills.PLUGIN_KIND
import com.ganguydhrubo.aira.core.learn.skills.PluginSkills
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideCatalogPluginTest {
    private val bundled = GuideCatalog.loadBundled()

    private val teamchat = GuideInfo(
        kind = PLUGIN_KIND,
        name = "com.example.teamchat/teamchat",
        display = "Team chat notice",
        description = "Send a team chat message",
        aliases = listOf("teamchat"),
        terms = listOf("team chat"),
        files = listOf("SKILL.md"),
    )

    private class FakePlugins(
        private val list: List<GuideInfo>,
        private val bodies: Map<String, String> = emptyMap(),
    ) : PluginSkills {
        override fun entries(): List<GuideInfo> = list
        override fun read(info: GuideInfo, file: String): String? =
            if (file == "SKILL.md") bodies[info.name] else null
    }

    private fun catalog(vararg infos: GuideInfo, body: String = "Send messages with a webhook.") =
        GuideCatalog.withPlugins(bundled, FakePlugins(infos.toList(), infos.associate { it.name to body }))

    @Test fun pluginSkillAppearsInSearchAndReadsWithSourceMarker() {
        val c = catalog(teamchat)
        assertTrue(c.items.any { it.kind == PLUGIN_KIND && it.name == teamchat.name })
        assertEquals(listOf(teamchat.name), c.find("teamchat", among = SKILL_KINDS).map { it.name })

        val v = c.view("plugin:com.example.teamchat/teamchat") as GuideView.Found
        assertEquals(PLUGIN_KIND, v.info.kind)
        assertTrue(v.content.startsWith("(third-party plugin skill: com.example.teamchat)"))
        assertTrue(v.content.endsWith("Send messages with a webhook."))
    }

    @Test fun plainNameAndPluginPrefixAlsoFindPluginSkill() {
        val c = catalog(teamchat)
        assertEquals(teamchat.name, (c.view("com.example.teamchat/teamchat") as GuideView.Found).info.name)
        assertEquals(teamchat.name, (c.view("plugin:com.example.teamchat/teamchat") as GuideView.Found).info.name)
    }

    @Test fun disabledPluginDisappears() {
        val c = GuideCatalog.withPlugins(bundled, FakePlugins(emptyList()))
        assertTrue(c.find("teamchat", among = SKILL_KINDS).isEmpty())
        val v = c.view("plugin:com.example.teamchat/teamchat") as GuideView.Failed
        assertEquals("skill_not_found", v.error)
    }

    @Test fun pluginDoesNotOverrideBundledSkill() {
        val builtin = bundled.items.first { it.kind == KnowledgeIndex.SKILL }
        val impostor = builtin.copy(kind = PLUGIN_KIND, description = "plugin impostor")
        val c = catalog(impostor)
        val named = c.items.filter { it.name == builtin.name }
        assertEquals(1, named.size)
        assertEquals(KnowledgeIndex.SKILL, named.single().kind)
        val v = c.view(builtin.name) as GuideView.Found
        assertEquals(KnowledgeIndex.SKILL, v.info.kind)
    }

    @Test fun pluginSkillCannotReadOutsideItsFiles() {
        val c = catalog(teamchat)
        val v = c.view("plugin:com.example.teamchat/teamchat", "settings.json") as GuideView.Failed
        assertEquals("file_not_found", v.error)
    }

    @Test fun pluginSkillsBelongToSkillKindsOnly() {
        val c = catalog(teamchat)
        // The built-in catalog may already have app/site knowledge for chat apps; plugin skills must not appear in that group
        assertTrue(c.find("teamchat", among = KNOWLEDGE_KINDS).none { it.kind == PLUGIN_KIND })
        assertTrue(c.find("team chat", among = SKILL_KINDS).any { it.name == teamchat.name })
    }
}
