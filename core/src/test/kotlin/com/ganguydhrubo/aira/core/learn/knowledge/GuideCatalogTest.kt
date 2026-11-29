package com.ganguydhrubo.aira.core.learn.knowledge

import com.ganguydhrubo.aira.core.tool.execute
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.cap.sandbox.FakeSandbox
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxStatus
import com.ganguydhrubo.aira.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import com.ganguydhrubo.aira.core.assembly.toolDispatcher

class GuideCatalogTest {
    /** A skill with a script manifest, placed in a temp directory as the classpath; one entry in the manifest has a missing file (build-time validation would block it, so the index is written directly here). */
    private val catalog: GuideCatalog by lazy {
        val root = Files.createTempDirectory("skills").toFile()
        File(root, KnowledgeIndex.RESOURCE).apply { parentFile.mkdirs() }.writeText(KnowledgeIndex.encode(listOf(
            IndexEntry(kind = "skill", name = "report", display = "Report", description = "Make reports",
                files = listOf("scripts/manifest.json", "scripts/tabulate.py", "scripts/fetch.mjs")),
        )))
        val dir = File(root, "skills/report").apply { mkdirs() }
        File(dir, "SKILL.md").writeText("---\nname: report\n---\nUse scripts/tabulate.py to summarise.")
        File(dir, "scripts").mkdirs()
        File(dir, "scripts/manifest.json").writeText(
            """[{"file":"scripts/tabulate.py","runnable":true},{"file":"scripts/fetch.mjs","runnable":true,"network":true},{"file":"scripts/missing.py","runnable":true}]""",
        )
        File(dir, "scripts/tabulate.py").writeText("print(1)")
        File(dir, "scripts/fetch.mjs").writeText("1")
        GuideCatalog.loadBundled(URLClassLoader(arrayOf(root.toURI().toURL()), null))
    }

    @Test fun sameNameInTwoKindsIsAmbiguous() {
        val root = Files.createTempDirectory("skills").toFile()
        File(root, KnowledgeIndex.RESOURCE).apply { parentFile.mkdirs() }.writeText(KnowledgeIndex.encode(listOf(
            IndexEntry(kind = "app", name = "phone", display = "Dialer", description = "Make calls"),
            IndexEntry(kind = "skill", name = "phone", display = "Handset", description = "Choose a phone"),
        )))
        for (k in listOf("app", "skill")) File(root, KnowledgeIndex.dirOf(k) + "/phone").apply { mkdirs() }.resolve(KnowledgeIndex.fileOf(k)).writeText("---\nname: phone\n---\n$k")
        val c = GuideCatalog.loadBundled(URLClassLoader(arrayOf(root.toURI().toURL()), null))
        assertEquals("ambiguous_skill", (c.view("phone") as GuideView.Failed).error)
        assertTrue((c.view("skill:phone") as GuideView.Found).content.endsWith("skill"))
    }

    @Test fun longAttachmentTruncated() {
        val big = testCatalog(siteMd("big.com", body = "see `references/big.md`"), "knowledge/sites/big.com/references/big.md" to "x".repeat(VIEW_LIMIT + 500))
        val v = big.view("site:big.com", "references/big.md") as GuideView.Found
        assertEquals("references/big.md", v.file)
        assertTrue(v.truncated)
        assertEquals(VIEW_LIMIT + 500, v.totalChars)
        assertTrue(v.content.startsWith(UNAVAILABLE_TOOLS_NOTE + "\n" + "x".repeat(VIEW_LIMIT)))
        assertTrue(v.content.endsWith("…(truncated; use file_path to view the other files)"))
        val short = big.view("site:big.com") as GuideView.Found
        assertTrue(!short.truncated && short.totalChars == short.content.length - UNAVAILABLE_TOOLS_NOTE.length - 1)
    }

    @Test fun noteDependsOnSandbox() {
        assertEquals(UNAVAILABLE_TOOLS_NOTE, toolsNote(false))
        assertEquals(SANDBOX_TOOLS_NOTE, toolsNote(true))
        val off = catalog.view("report") as GuideView.Found
        assertTrue(off.content.startsWith(UNAVAILABLE_TOOLS_NOTE))
        val on = catalog.view("report", note = toolsNote(true)) as GuideView.Found
        assertTrue(on.content.startsWith(SANDBOX_TOOLS_NOTE))
        assertEquals("skills/report", catalog.scriptSource(on.info))
        // Only the manifest and the files it lists that really exist are synced into the sandbox
        assertEquals(setOf("skills/report/scripts/manifest.json", "skills/report/scripts/tabulate.py", "skills/report/scripts/fetch.mjs"), catalog.scriptFiles().keys)
    }

    @Test fun skillViewListsScripts() = runTest {
        val sb = FakeSandbox()
        sb.manifests["skills/report"] = listOf(
            ScriptEntry("scripts/tabulate.py", runnable = true),
            ScriptEntry("scripts/fetch.mjs", runnable = true, network = true),
            ScriptEntry("scripts/login.py", runnable = false, reason = "Needs account authorization"),
        )
        val call = Part.ToolCall("v1", "skill_read", """{"name":"report"}""")
        val r = Json.parseToJsonElement(toolDispatcher(FakeScreen(), skills = catalog, sandbox = sb).execute(call).content.toString()).jsonObject
        assertEquals("skills/report", r["scriptSource"]!!.jsonPrimitive.content)
        val scripts = r["scripts"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("true", "false", "false"), scripts.map { it["runnable"]!!.jsonPrimitive.content })
        assertEquals(ScriptManifest.NEEDS_NETWORK, scripts[1]["reason"]!!.jsonPrimitive.content)
        assertEquals("Needs account authorization", scripts[2]["reason"]!!.jsonPrimitive.content)
        assertTrue(r["content"]!!.jsonPrimitive.content.startsWith(SANDBOX_TOOLS_NOTE))
        // Before listing the manifest, first check the skill directory against the packaged copy
        assertEquals(1, sb.prepares)
        // Still getting ready: no scripts listed (the manifest waits until ready), but the tool is already provided, and the note is given as for runnable scripts
        sb.status = SandboxStatus.NotInstalled
        val pending = Json.parseToJsonElement(toolDispatcher(FakeScreen(), skills = catalog, sandbox = sb).execute(call).content.toString()).jsonObject
        assertNull(pending["scripts"])
        assertTrue(pending["content"]!!.jsonPrimitive.content.startsWith(SANDBOX_TOOLS_NOTE))
        // Device not supported: no sandbox tools
        sb.status = SandboxStatus.Unsupported("x86")
        val off = Json.parseToJsonElement(toolDispatcher(FakeScreen(), skills = catalog, sandbox = sb).execute(call).content.toString()).jsonObject
        assertNull(off["scripts"])
        assertTrue(off["content"]!!.jsonPrimitive.content.startsWith(UNAVAILABLE_TOOLS_NOTE))
    }
}
