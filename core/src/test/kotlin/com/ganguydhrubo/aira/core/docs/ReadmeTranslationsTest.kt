package com.ganguydhrubo.aira.core.docs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The translations under docs/readme/ keep up with the English README.md:
 *  - each begins with `<!-- translated-from: README.md @ <fingerprint> -->`; when README.md changes and a translation doesn't, this fails;
 *  - each has as many `## ` sections and the same local images as README.md.
 * Generated sections live only in README.md, guarded by [ReadmeSectionsTest].
 */
class ReadmeTranslationsTest {
    private val root = File("..").canonicalFile
    private val source get() = File(root, ReadmeSections.README).readText()

    @Test fun translationsAreUpToDate() {
        val current = fingerprint(source)
        val stale = TRANSLATIONS.mapNotNull { name ->
            val marker = MARKER.find(File(root, name).readText())?.groupValues?.get(1)
            when (marker) {
                null -> "$name is missing <!-- translated-from: README.md @ $current --> at the top"
                current -> null
                else -> "$name was translated from an older README.md ($marker); update the translation to match the changes in README.md, then change the translated-from at the top to $current"
            }
        }
        assertTrue("The README translations are out of date (the current fingerprint of README.md is $current):\n" + stale.joinToString("\n"), stale.isEmpty())
    }

    @Test fun translationsKeepStructure() {
        val sections = sections(source)
        val images = localImages(source, ReadmeSections.README)
        val bad = TRANSLATIONS.flatMap { name ->
            val text = File(root, name).readText()
            listOfNotNull(
                sections(text).takeIf { it != sections }?.let { "$name has $it ## sections, README.md has $sections" },
                localImages(text, name).takeIf { it != images }?.let { "The local images of $name differ from README.md: ${it - images} extra, ${images - it} missing" },
            )
        }
        assertTrue("The README translations are structurally different from README.md:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun translationsHaveNoGeneratedBlocks() {
        val bad = TRANSLATIONS.filter { "<!-- generated:" in File(root, it).readText() }
        assertTrue("Generated sections belong only in README.md: $bad", bad.isEmpty())
    }

    @Test fun fingerprintIgnoresGeneratedBlocksAndLineEndings() {
        val a = "before\n${ReadmeSections.start("x")}\nold\n${ReadmeSections.end("x")}\nafter\n"
        val b = "before\r\n${ReadmeSections.start("x")}\r\nnew list\r\n${ReadmeSections.end("x")}\r\nafter\r\n"
        assertEquals(fingerprint(a), fingerprint(b))
        assertNotEquals(fingerprint(a), fingerprint(a.replace("after", "changed")))
        assertEquals(12, fingerprint(a).length)
    }

    companion object {
        /** The translations are all under docs/, and the docsDir input of the test in core/build.gradle.kts already covers it; if placed elsewhere another input must be added. */
        val TRANSLATIONS =
            listOf("ja", "ko", "es").map { "docs/readme/README.$it.md" }
        private val MARKER = Regex("""<!-- translated-from: README\.md @ ([0-9a-f]+) -->""")
        private val GENERATED = Regex("""<!-- generated:([\w-]+):start -->.*?<!-- generated:\1:end -->""", RegexOption.DOT_MATCHES_ALL)

        /** The SHA-256 of README.md after removing the generated sections (together with their markers) and unifying line endings, the first 12 hex digits. The generated sections change with the code and are not a change the translations must follow. */
        fun fingerprint(readme: String): String {
            val text = GENERATED.replace(readme.replace("\r\n", "\n"), "")
            return MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
        }

        private fun prose(text: String): List<String> {
            var fenced = false
            return text.lines().filter { line ->
                if (line.trimStart().startsWith("```")) { fenced = !fenced; false } else !fenced
            }
        }

        private fun sections(text: String) = prose(text).count { it.startsWith("## ") }

        private val IMAGE = Regex("""<img\s[^>]*\bsrc="([^"]+)"|!\[[^\]]*]\(([^)\s]+)""")

        /** The local images in [text], resolved by the directory of the file [path] it is in (relative to the repository root) into paths in the repository, so different relative spellings in each language can still be compared. */
        private fun localImages(text: String, path: String): Set<String> {
            val dir = File(path).parentFile
            return IMAGE.findAll(prose(text).joinToString("\n")).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                .filter { "://" !in it }.map { (if (dir == null) File(it) else File(dir, it)).normalize().invariantSeparatorsPath }.toSet()
        }
    }
}
