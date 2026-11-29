package com.ganguydhrubo.aira.core.learn.knowledge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class KnowledgeIndexTest {
    private fun errors(vararg files: Pair<String, String>): List<String> {
        val root = Files.createTempDirectory("kn").toFile().apply { deleteOnExit() }
        files.forEach { (p, t) -> File(root, p).apply { parentFile.mkdirs() }.writeText(t) }
        return KnowledgeIndex.build(root).errors
    }

    private fun assertError(part: String, vararg files: Pair<String, String>) {
        val e = errors(*files)
        assertTrue("expected an error with '$part', got $e", e.any { part in it })
    }

    @Test fun validTreeIndexesAllKinds() {
        val loader = fixtureLoader(mapOf(
            appMd("shop", listOf("com.shop"), sites = listOf("shop.com"), extra = "package_aliases: [\"Corner Shop | com.shop\"]\n"),
            siteMd("shop.com", apps = listOf("shop"), body = "see `references/a.md`", domains = listOf("shop.com", "www.shop.cn")),
            "knowledge/sites/shop.com/references/a.md" to "attachment",
            skillMd("buy", apps = listOf("shop"), sites = listOf("shop.com"), extra = "terms: [shopping]\n"),
        ))
        val rows = GuideCatalog.loadBundled(loader).rows
        assertEquals(listOf("app:shop", "site:shop.com", "skill:buy"), rows.map { "${it.kind}:${it.name}" })
        assertEquals(mapOf("Corner Shop" to "com.shop"), rows[0].packageAliases)
        assertEquals(listOf("shopping"), rows[2].terms)
        assertEquals(listOf("shop.com", "shop.cn"), rows[1].domains)
        assertEquals(listOf("references/a.md"), rows[1].files)
    }

    @Test fun requiredFieldsAndLimits() {
        assertError("missing header", "knowledge/apps/a/APP.md" to "no header")
        assertError("must match the directory name", appMd("a", listOf("p.a")).let { (p, t) -> p.replace("/a/", "/b/") to t })
        assertError("missing packages", appMd("a", emptyList()))
        assertError("unknown key assistent", appMd("a", listOf("p.a"), extra = "assistent: little helper\n"))
        // Metadata keys carried over from the migration have been removed; writing one is reported
        listOf("risk: read", "status: draft", "updated: 2026-10-24", "verified_on: x")
            .forEach { assertError("unknown key ${it.substringBefore(':')}", appMd("a", listOf("p.a"), extra = "$it\n")) }
        assertError("terms can only be written by skills", appMd("a", listOf("p.a"), extra = "terms: [shopping]\n"))
        assertError("terms can only be written by skills", siteMd("a.com").let { (p, t) -> p to t.replace("mode: desktop\n", "mode: desktop\nterms: [shopping]\n") })
        assertError("description is longer than", appMd("a", listOf("p.a")).let { (p, t) -> p to t.replace("description: a description", "description: " + "x".repeat(161)) })
        assertError("over 6000", appMd("a", listOf("p.a"), body = "x".repeat(6001)))
        assertError("mode can only be", siteMd("a.com").let { (p, t) -> p to t.replace("mode: desktop\n", "") })
        // pace: apps and sites can write it, and only careful is accepted; skills cannot write it
        assertError("pace can only be", siteMd("a.com").let { (p, t) -> p to t.replace("mode: desktop\n", "mode: desktop\npace: slow\n") })
        assertError("pace can only be", appMd("a", listOf("p.a"), extra = "pace: slow\n"))
        assertError("pace can only be written by apps and sites", skillMd("s", extra = "pace: careful\n"))
        assertTrue(errors(appMd("a", listOf("p.a"), extra = "pace: careful\n")).isEmpty())
        val careful = siteMd("a.com").let { (p, t) -> p to t.replace("mode: desktop\n", "mode: desktop\npace: careful\n") }
        assertTrue(errors(careful).isEmpty())
        assertError("must be in domains", siteMd("a.com", domains = listOf("b.com")))
        assertError("missing SKILL.md", "skills/x/notes.md" to "x")
        assertError("in links cannot be used", appMd("a", listOf("p.a"), extra = "links: [\"File | file:///sdcard/a\"]\n"))
        // A skill body has no limit
        assertTrue(errors(skillMd("long", body = "x".repeat(5000))).isEmpty())
    }

    @Test fun uniqueNamesPackagesAndDomains() {
        assertError("package p.a is declared by several apps", appMd("a", listOf("p.a")), appMd("b", listOf("p.a")))
        assertError("domain a.com is declared by several sites", siteMd("a.com"), siteMd("b.com", domains = listOf("b.com", "a.com")))
        assertError("name dup is duplicated", appMd("dup", listOf("p.a")), skillMd("dup"))
    }

    @Test fun linksMustExistBothWays() {
        assertError("a.com in sites does not exist", appMd("a", listOf("p.a"), sites = listOf("a.com")))
        assertError("apps is missing a", appMd("a", listOf("p.a"), sites = listOf("a.com")), siteMd("a.com"))
        assertError("nope in apps does not exist", skillMd("s", apps = listOf("nope")))
    }

    @Test fun referencedAttachmentsMustExist() {
        assertError("attachment references/x.md does not exist", appMd("a", listOf("p.a"), body = "read `references/x.md`"))
        // When another entry is named, look in that entry
        assertTrue(errors(appMd("a", listOf("p.a"), body = "read `skill:s` and its `references/x.md`"), skillMd("s"), "skills/s/references/x.md" to "x").isEmpty())
        assertError("the mentioned skill:t does not exist", appMd("a", listOf("p.a"), body = "see skill:t"))
        assertError("scripts/run.py marked runnable in the manifest does not exist", skillMd("s"), "skills/s/scripts/manifest.json" to """[{"file":"scripts/run.py","runnable":true}]""")
    }

    @Test fun localPathsRejectedExceptLicenseFiles() {
        assertTrue(errors(appMd("a", listOf("p.a"), body = "see /Users/me/x")).any { "local path" in it })
        assertTrue(errors(appMd("a", listOf("p.a")), "knowledge/apps/a/assets/LICENSE.md" to "/Users/me/x").isEmpty())
    }
}
