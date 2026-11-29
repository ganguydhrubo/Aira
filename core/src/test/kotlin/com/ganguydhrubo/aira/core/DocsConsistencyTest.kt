package com.ganguydhrubo.aira.core

import com.ganguydhrubo.aira.core.assembly.knownToolNames
import com.ganguydhrubo.aira.core.frontdesk.DeskToolSet
import com.ganguydhrubo.aira.core.frontdesk.DeskTools
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Documents and code do not drift apart: file paths, Kotlin class names and tool names wrapped in backticks in the documents must really exist in the repository.
 * Scope: README.md, all .md under docs/ (including each language's README in docs/readme/), eval/README.md, tools/sandbox/README.md.
 * Also, these same documents do not hard-code counts that change (how many built-in knowledge items, tools, providers, evaluation tasks there are), see [docsDoNotHardCodeCounts].
 *
 * Only the form "the whole backtick content is a single identifier" is checked; the following are never checked (rules, not an allowlist):
 *  - fenced code blocks (```) are skipped whole; inline backticks containing whitespace are commands or code snippets;
 *  - those containing < > * ... { } ( ) = : " ' $ , ; | # are placeholders, wildcards, calls, key-values or example values;
 *  - those starting with / or ~ are device or system paths, and those containing :// are URLs;
 *  - paths: with a /, only if the first segment is a directory or file that really exists under the repository root is it checked (`files/sandbox/rootfs`, `read/system` and the like are runtime products or category names);
 *    without a /, only code-type extensions (kt, py, xml and so on) are checked, since json, md, txt and the like are often runtime products;
 *    when checking: it exists directly under the root, or is a shorthand of "module/package path/file" (`app/task/X.kt`), or has the middle omitted with ... (`core/.../X.kt`), or the short file name is anywhere in the repository;
 *  - class names: UpperCamelCase with at least two capital letters (a word like `Aira` is not taken as a class name); there is a class/object/interface/typealias
 *    declaration or a same-named file in the source of core or app (including tests); classes imported in the source from packages outside this repository (Android, JDK, libraries) are not this repository's business;
 *  - tool names: only snake_case whose first segment is the first segment of an existing tool name is checked (a parameter name like `max_seconds` is not), against [knownToolNames],
 *    which is the list at the tool registration place, not a golden snapshot.
 */
class DocsConsistencyTest {
    private val root = File("..").canonicalFile
    private val skipDirs = setOf("build", ".gradle", ".git", ".kotlin", ".idea", "reference", "dist", ".claude", ".omc", "node_modules")

    private val repoFiles: List<String> by lazy {
        root.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toList()
    }
    private val repoDirs: List<String> by lazy {
        root.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isDirectory && it != root }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toList()
    }

    private val sourceFiles: List<File> by lazy {
        listOf("core/src", "app/src").map { File(root, it) }.filter { it.isDirectory }
            .flatMap { d -> d.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }
    }
    private val sourceText: String by lazy { sourceFiles.joinToString("\n") { it.readText() } }
    private val sourceNames: Set<String> by lazy { sourceFiles.map { it.nameWithoutExtension }.toSet() }

    private fun docs(): List<File> {
        val list = mutableListOf(File(root, "README.md"), File(root, "eval/README.md"), File(root, "tools/sandbox/README.md"))
        File(root, "docs").takeIf { it.isDirectory }?.walkTopDown()?.filter { it.isFile && it.extension == "md" }?.let { list += it }
        return list.filter { it.isFile }
    }

    /** After removing fenced code blocks, take the contents of all inline backticks. */
    private fun spans(text: String): List<String> {
        var fenced = false
        val prose = text.lines().filter { line ->
            if (line.trimStart().startsWith("```")) { fenced = !fenced; false } else !fenced
        }.joinToString("\n")
        return Regex("`([^`\n]+)`").findAll(prose).map { it.groupValues[1].trim() }.toList()
    }

    private val notIdentifier = Regex("""[\s<>*…{}()=:"'$,;|#]""")
    private val pathExtensions = setOf("kt", "kts", "java", "md", "json", "xml", "txt", "yml", "yaml", "gradle", "toml", "properties", "py", "sh", "js", "html", "pro", "aidl", "cpp", "h")
    private val tool = Regex("""[a-z][a-z0-9]*(_[a-z0-9]+)+""")
    // A status code is not a model tool name, even if its prefix is the same as a tool's; the same for field names in messaging-app messages (not tools sent to the model).
    private val nonToolNames = setOf("copy_not_found", "copy_not_opened", "task_progress", "image_item")

    /**
     * Tools the foreground (chat, calls) registers for the model: defined in [DeskTools], not in the Agent's tool table; when the documents mention them they are let through as "really exist".
     * Plus `aira_request` from the earlier call design draft: it has since been replaced by these tools after the foreground went live; the design draft records the plan of that time and is not changed.
     */
    private val sessionToolNames: Set<String> =
        DeskToolSet.entries.flatMap(DeskTools::specs).map { it["name"]!!.jsonPrimitive.content }.toSet() + "aira_request"
    private val classLike = Regex("""[A-Z][A-Za-z0-9]*""")

    private val toolNames: Set<String> by lazy { knownToolNames() }
    private val toolPrefixes: Set<String> by lazy { toolNames.map { it.substringBefore('_') }.toSet() }

    /**
     * Names of the computer/remote API, not tool names sent to the model. `aira_` is now the prefix of the self tools, so these
     * remote call names can no longer be let through automatically by "prefix not recognised"; they are listed one by one.
     */
    private val remoteApiNames = setOf(
        "aira_run_task", "aira_task_status", "aira_wait_task", "aira_answer", "aira_steer_task",
        "aira_cancel_task", "aira_list_tasks", "aira_device_state", "aira_wake_device", "aira_unlock_device",
        // Names of the computer-side control API (not tools sent to the model); because task_memory_* made `task_` a tool prefix, they too must be listed one by one.
        "task_steer", "task_id", "task_recovery", "task_files", "task_interrupted", "task_result_v2",
    )

    private fun isPath(s: String): Boolean =
        !s.startsWith("/") && !s.startsWith("~") && "://" !in s &&
            ('/' in s || s.substringAfterLast('.', "").let { it in pathExtensions && s.length > it.length + 1 })

    /** What the documents write about exists only when the App runs (directories and files on the device) and is not in the repository; the reason is spelled out for each. */
    private val runtimeOnly = mapOf(
        "eval/logged-in.txt" to "The evaluation's manual sign-in mark, kept in the App's external files directory on the device, not in the repository",
        "usb-start.sh" to "The phone helper's start script is written by the App to the device's external files directory, not in the repository",
        "connect-computer.sh" to "The computer connection script is written by the App to the device's external files directory, not in the repository",
    )

    /** Only a path starting with a first-level directory or file that really exists under the repository root, and a short code-type file name, refer to things in the repository; the rest are runtime products or relative spellings. */
    private val topLevel: Set<String> by lazy { File(root, ".").list().orEmpty().filter { it !in skipDirs }.toSet() }
    private val codeExtensions = setOf("kt", "kts", "java", "py", "sh", "gradle", "xml", "aidl", "cpp", "h")

    private fun pathExists(rel: String): Boolean {
        val clean = rel.removePrefix("./").trimEnd('/')
        if (clean.isEmpty() || clean in runtimeOnly) return true
        val dir = rel.endsWith("/")
        // The form with the middle omitted by ...: it starts with a real directory prefix and ends with the end of some file path (the extension may be left out)
        if ("..." in clean) {
            val head = clean.substringBefore("...").trimEnd('/')
            val tail = clean.substringAfterLast("...").trimStart('/')
            return repoFiles.any { f -> f.startsWith(head) && (f.endsWith("/$tail") || f.substringBeforeLast('.').endsWith("/$tail")) }
        }
        if ('/' !in clean) {
            return if (clean.substringAfterLast('.', "") in codeExtensions) repoFiles.any { it == clean || it.endsWith("/$clean") } else true
        }
        val first = clean.substringBefore('/')
        if (first !in topLevel) return true
        if (File(root, clean).exists()) return true
        // Shorthand of "module/package path/file" (such as app/task/X.kt meaning app/src/main/java/.../task/X.kt): any path under the module ending with the latter part is enough
        val rest = clean.substringAfter('/')
        return if (dir) repoDirs.any { it.startsWith("$first/") && (it.endsWith("/$rest")) }
        else repoFiles.any { it.startsWith("$first/") && it.endsWith("/$rest") }
    }

    private fun classExists(name: String): Boolean =
        name in sourceNames || Regex("""\b(class|object|interface|typealias)\s+$name\b""").containsMatchIn(sourceText)

    private fun importedFromOutside(name: String): Boolean =
        Regex("""(?m)^import\s+(?!com\.ganguydhrubo\.aira\.)[\w.]+\.$name\b""").containsMatchIn(sourceText)

    private fun problems(doc: File): List<String> {
        val rel = doc.relativeTo(root).invariantSeparatorsPath
        return spans(doc.readText()).distinct().mapNotNull { s ->
            if (notIdentifier.containsMatchIn(s)) return@mapNotNull null
            when {
                isPath(s) -> if (pathExists(s)) null else "$rel: path `$s` cannot be found in the repository"
                tool.matches(s) -> if (s in remoteApiNames || s in nonToolNames || s in sessionToolNames || s.substringBefore('_') !in toolPrefixes || s in toolNames) null else "$rel: tool name `$s` is not among the existing tools"
                classLike.matches(s) && s.count { it.isUpperCase() } >= 2 && s.any { it.isLowerCase() } ->
                    if (classExists(s) || importedFromOutside(s)) null else "$rel: class name `$s` cannot be found in the source of core/app"
                else -> null
            }
        }
    }

    /**
     * Counts that change are not hard-coded: wording such as "18 apps", "60+ tools" or "128 evaluation tasks" goes stale as soon as content is added.
     * To list them, use the generated sections in the README (`./gradlew updateReadme`); a line that really must state a count gets [countOk] at its end, with the reason.
     */
    private val hardCount = Regex(
        """\b\d+\+?\s+(built-in\s+)?(apps?|websites?|sites?|skills?|tools?|providers?|presets?|(on-device\s+)?eval\s+tasks?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val countOk = "<!-- count-ok -->"

    @Test fun docsDoNotHardCodeCounts() {
        val bad = docs().flatMap { doc ->
            val rel = doc.relativeTo(root).invariantSeparatorsPath
            doc.readLines().withIndex().filter { (_, line) -> countOk !in line && hardCount.containsMatchIn(line) }
                .map { (i, line) -> "$rel:${i + 1}: \"${hardCount.find(line)!!.value}\"" }
        }
        assertTrue("The documents hard-code counts that change; rephrase without a count (use the README's generated sections for lists):\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun countPatternCatchesTypicalWording() {
        listOf(
            "18 apps", "12 websites", "4 skills", "60 tools", "60+ tools", "7 providers", "18 built-in apps", "128 eval tasks").forEach {
            assertTrue(it, hardCount.containsMatchIn(it))
        }
        listOf("up to 3 knowledge items", "at most 9 at a time", "at most 3 per task, with linked skills",
            "Android 13 and later", "python3 tools/x.py", "up to 3 notes", "arm64 devices").forEach {
            assertTrue(it, !hardCount.containsMatchIn(it))
        }
    }

    @Test fun inputsAreFound() {
        assertTrue("Cannot find the repository root (the working directory should be core/)", File(root, "settings.gradle.kts").isFile)
        assertTrue("No documents found", docs().size >= 5)
        assertTrue(toolNames.contains("knowledge_read"))
        assertTrue(classExists("ToolDef"))
        // The foreground's tools (registered by both chat and calls) count as existing when the documents mention them
        assertTrue(sessionToolNames.containsAll(listOf("dispatch_task", "add_to_task", "answer_task", "cancel_task", "ask_owner")))
        assertTrue(spans(docs().joinToString("\n") { it.readText() }).size > 50)
    }

    @Test fun docsMentionOnlyThingsThatExist() {
        // Implementation plans intentionally name files and classes that later tasks will create.
        val bad = docs().filterNot {
            it.relativeTo(root).invariantSeparatorsPath.startsWith("docs/design/plans/")
        }.flatMap(::problems)
        assertTrue("The documents mention things that are not in the repository:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
