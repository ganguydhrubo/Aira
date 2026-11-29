package com.ganguydhrubo.aira.core.action

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Boundary of the execution entry: the constructor of [com.ganguydhrubo.aira.core.tool.ActionPass] is internal, so the App module cannot build one;
 * within core this guards that only core.action builds it and only core.action calls the irreversibility judgement and the consent check.
 * Package dependencies go one way only: core.action and core.guard do not depend on core.agent, which schedules them.
 */
class SingleEntryTest {
    private val action = File("src/main/kotlin/com/ganguydhrubo/aira/core/action").canonicalPath + File.separator
    private val roots = listOf(File("src/main/kotlin"), File("../app/src/main/java"))

    /** Lines of code in the source (whole-line comments do not count; strings and URLs inside a line count as usual). */
    private fun codeLines(): List<Triple<File, Int, String>> = roots.filter { it.isDirectory }.flatMap { root ->
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val t = line.trim()
                if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) null else Triple(f, i + 1, line)
            }
        }.toList()
    }

    private fun outsideAction(f: File) = !f.canonicalPath.startsWith(action)

    private fun offenders(pattern: Regex) = codeLines()
        .filter { (f, _, line) -> outsideAction(f) && pattern.containsMatchIn(line) }
        .map { (f, n, line) -> "${f.path}:$n: ${line.trim()}" }

    @Test fun sourcesAreFound() {
        assertTrue("source directory not found (the working directory should be core/)", roots.first().isDirectory)
        assertTrue(codeLines().any { (f, _, line) -> !outsideAction(f) && "ActionPass()" in line })
    }

    @Test fun onlyTheExecutorHoldsThePass() {
        val bad = offenders(Regex("""\bActionPass\s*\(""")).filterNot { "class ActionPass" in it }
        assertTrue("these places build an execution pass themselves, bypassing the execution entry:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun onlyTheExecutorDecides() {
        val bad = offenders(Regex(
            """IrreversibleDetector\s*\.\s*(needsCheck|classify|hasLabelAt|unresolved)\b|\.\s*permits\s*\(|\.\s*noteWrite\s*\(|\bIrreversibleDetector\s*[,)]"""
        ))
        assertTrue("these places judge directly, bypassing the execution entry:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun actionAndGuardDoNotDependOnTheLoop() {
        val bad = listOf("action", "safety/guard").flatMap { pkg ->
            File("src/main/kotlin/com/ganguydhrubo/aira/core/$pkg").walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
                f.readLines().filter { it.startsWith("import com.ganguydhrubo.aira.core.agent.") }.map { "${f.path}: $it" }
            }.toList()
        }
        assertTrue("the execution entry and the guards depend on the main loop in reverse:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
