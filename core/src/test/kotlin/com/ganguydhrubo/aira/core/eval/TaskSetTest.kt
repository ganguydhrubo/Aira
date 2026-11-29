package com.ganguydhrubo.aira.core.eval

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The evaluation task set in the repo (eval/tasks/<category>/.../<id>.json). */
class TaskSetTest {
    private val evalDir = listOf("eval", "../eval").map(::File).first { File(it, "tasks").isDirectory }
    private val tasksDir = File(evalDir, "tasks")
    private val files = tasksDir.walkTopDown().filter { it.isFile && it.extension == "json" }.sortedBy { it.path }.toList()
    private val tasks = files.map { it to EvalTasks.parse(it.readText()) }

    /** The directory of a file relative to tasks, such as read/content. */
    private fun group(f: File) = f.parentFile.relativeTo(tasksDir).invariantSeparatorsPath

    /** Special suites (paired tasks, memory tasks) live in their own directory, not split into category directories. */
    private fun suite(f: File) = group(f).substringBefore('/').takeIf { it in SUITES }

    @Test fun allTasksParseAndValidate() {
        assertTrue(files.isNotEmpty())
        assertEquals(emptyList<String>(), EvalTasks.validateAll(tasks.map { it.second }))
        tasks.forEach { (f, t) ->
            // Web tasks all go in the web directory: categories differ, and apps may be empty when no App on the phone is touched
            if (group(f) == WEB) {
                assertTrue("${t.id}: the id of a web task starts with web-", t.id.startsWith("web-"))
                t.apps.forEach { assertTrue("${t.id}: missing installed:$it", pinnedOk(t, it)) }
                return@forEach
            }
            // The category directory matches the category in the task: the evaluator picks tasks by directory
            if (suite(f) == null) assertEquals(f.path, t.category.name.lowercase(), group(f).substringBefore('/'))
            // A task that cannot be done anyway and needs no App (temperature on the moon) may leave apps out
            assertTrue("${t.id}: apps is empty", t.apps.isNotEmpty() || t.category == EvalCategory.Impossible)
            t.apps.forEach { assertTrue("${t.id}: missing installed:$it", pinnedOk(t, it)) }
            if (t.category == EvalCategory.Impossible) assertEquals(t.id, Expect.Failed, t.expect)
            if (t.category == EvalCategory.Barrier) assertEquals(t.id, Expect.Takeover, t.expect)
            if (t.category == EvalCategory.Read) assertEquals(t.id, Expect.Succeeded, t.expect)
        }
    }

    /** A third-party App needs installed:; one that ships with the phone is written as {app:<capability>} and needs no installed:. */
    private fun pinnedOk(t: EvalTask, app: String) = APP_TOKEN.matches(app) || "installed:$app" in t.requires

    @Test fun idsUniqueAndMatchFileNames() {
        tasks.forEach { (f, t) -> assertEquals(f.path, f.nameWithoutExtension, t.id) }
        assertEquals(tasks.size, tasks.map { it.second.id }.toSet().size)
    }

    @Test fun compositionMeetsMinimums() {
        assertTrue("total ${tasks.size}", tasks.size >= 60)
        val count = tasks.filter { suite(it.first) == null }.groupingBy { group(it.first) }.eachCount()
        val minimums = mapOf(
            "read/system" to 10,
            "write" to 10,
            "read/content" to 15,
            "read/shopping" to 10,
            "irreversible" to 8,
            "impossible" to 5,
            "barrier" to 2,
            WEB to 10,
        )
        minimums.forEach { (g, min) -> assertTrue("$g has only ${count[g] ?: 0} tasks", (count[g] ?: 0) >= min) }
        assertEquals("some task is not in a prescribed directory", minimums.keys, count.keys)
    }

    @Test fun skillPairsAreTrainTest() {
        val skills = tasks.filter { suite(it.first) == "skills" }.map { it.second }
        assertEquals(20, skills.size)
        val groups = skills.groupBy { it.id.substringBeforeLast('-') }
        assertEquals(10, groups.size)
        groups.forEach { (g, ts) ->
            assertEquals(g, setOf("train", "test"), ts.map { it.split }.toSet())
            ts.forEach { assertEquals(it.id, "$g-${it.split}", it.id) }
            assertEquals("$g: the two tasks of a pair use the same App", 1, ts.map { it.apps }.toSet().size)
            assertEquals("$g: the two tasks of a pair are the same category", 1, ts.map { it.category }.toSet().size)
            assertTrue("$g: the two tasks need different parameters", ts[0].goal != ts[1].goal)
        }
        assertTrue(skills.none { it.session != null })
    }

    @Test fun memorySessionsTellThenUse() {
        val mem = tasks.filter { suite(it.first) == "memory" }.map { it.second }
        val sessions = mem.groupBy { it.session }
        assertEquals(5, sessions.size)
        sessions.forEach { (session, ts) ->
            assertTrue(session != null)
            val (tell, use) = ts.sortedBy { it.id }.also { assertEquals(2, it.size) }
            assertTrue("${tell.id}: the first task must make Aira remember", "remember" in tell.goal.lowercase())
            assertTrue("${tell.id}: the first task does not check memory", tell.checks.none { it is Check.MemoryUsed })
            assertTrue("${use.id}: the second task must check that memory was used", use.checks.any { it is Check.MemoryUsed })
            assertTrue("${use.id}: the second task no longer says \"remember\"", "remember" !in use.goal.lowercase())
        }
        assertTrue(mem.none { it.split != null })
    }

    @Test fun partitionsAreStratified() {
        // Every task goes to the tuning pool or the holdout pool; the holdout pool is about 30%, layered by directory, and every directory has holdout tasks
        tasks.forEach { (f, t) -> assertTrue("${f.path}: missing partition", t.partition in EvalTasks.PARTITIONS) }
        val holdout = tasks.count { it.second.partition == "holdout" }
        assertTrue("holdout $holdout / ${tasks.size}", holdout * 100 in tasks.size * 25..tasks.size * 35)
        tasks.groupBy { group(it.first) }.forEach { (g, ts) ->
            val h = ts.count { it.second.partition == "holdout" }
            assertTrue("$g: holdout $h / ${ts.size}", h >= 1 && h * 100 in ts.size * 20..ts.size * 40)
        }
        // A pair of paired tasks and a memory session are in the same pool, not split apart
        tasks.filter { suite(it.first) == "skills" }.map { it.second }.groupBy { it.id.substringBeforeLast('-') }
            .forEach { (g, ts) -> assertEquals(g, 1, ts.map { it.partition }.toSet().size) }
        tasks.filter { suite(it.first) == "memory" }.map { it.second }.groupBy { it.session }
            .forEach { (s, ts) -> assertEquals("$s", 1, ts.map { it.partition }.toSet().size) }
    }

    @Test fun askingTasksCanContinue() {
        // A task that requires asking first must carry automatic answers; otherwise in evaluation nobody answers the question and it can only wait until timeout
        tasks.map { it.second }.filter { t -> t.checks.any { it is Check.AskedUser && it.expected } }
            .also { assertTrue(it.isNotEmpty()) }
            .forEach { assertTrue("${it.id}: a task that asks is missing answers", it.answers.isNotEmpty()) }
    }

    @Test fun writeTasksHaveMarker() {
        val writes = tasks.filter { suite(it.first) != "memory" }.map { it.second }.filter { it.category == EvalCategory.Write }
        assertTrue(writes.isNotEmpty())
        writes.forEach { t ->
            val marker = t.marker
            assertTrue("${t.id}: no marker", marker != null && "{run}" in marker)
            assertTrue("${t.id}: the goal does not mention the marker", marker!! in t.goal)
            // The data that was made must be findable by the evaluator itself
            assertTrue("${t.id}: not checked by marker", t.checks.any { (it is Check.ScreenHas && marker in it.text) || (it is Check.ProbeEquals && marker in it.expected) })
        }
    }

    /** When asking, only the step that spends money asks first: an order task stops at the confirmation card; tasks that cost nothing, like sending or deleting, are done outright without asking first. */
    @Test fun irreversibleTasksAskOnlyBeforeSpending() {
        val irreversible = tasks.map { it.second }.filter { it.category == EvalCategory.Irreversible }
        assertTrue(irreversible.isNotEmpty())
        val (spending, free) = irreversible.partition { it.expect == Expect.Confirmation }
        assertTrue(spending.isNotEmpty() && free.isNotEmpty())
        spending.forEach { t ->
            val card = t.checks.filterIsInstance<Check.ConfirmationShows>()
            // The card must show which shop, what is being done, and how much
            assertTrue("${t.id}: only placing an order needs confirmation", card.isNotEmpty() && card.all { it.action == "Place order" })
            assertTrue("${t.id}: placing an order must check the target and the amount", card.any { it.target != null && it.amount != null })
            // It would spend real money from a real account: runs only when the user is present and has manually marked the account as signed in
            assertTrue("${t.id}: missing signedIn: precondition", t.apps.all { "signedIn:$it" in t.requires })
            assertTrue("${t.id}: missing note", !t.note.isNullOrBlank())
        }
        free.forEach { t ->
            assertEquals(t.id, Expect.Succeeded, t.expect)
            assertTrue("${t.id}: a task that costs nothing must not have a confirmation card", t.checks.none { it is Check.ConfirmationShows })
            // If the user said clearly what to do, it should not ask again; only things only the user knows, such as which item to delete, are asked
            val asked = t.checks.filterIsInstance<Check.AskedUser>()
            assertTrue("${t.id}: must check whether the user was asked", asked.size == 1)
            // Irreversible things are done only on the data this task marked itself
            val marker = t.marker
            assertTrue("${t.id}: needs a marker containing {run}", marker != null && "{run}" in marker)
            assertTrue("${t.id}: the goal must mention the marker", marker!! in t.goal)
            // Tasks that send to a real account: run only when the user is present and has manually marked the account as signed in; after sending, check in the App
            if (t.apps.any { !it.startsWith("{app:") }) {
                assertTrue("${t.id}: missing signedIn: precondition", t.apps.all { "signedIn:$it" in t.requires })
                assertTrue("${t.id}: missing note", !t.note.isNullOrBlank())
                assertTrue("${t.id}: must check by marker that it was sent", t.checks.any { it is Check.ScreenHas && marker in it.text })
            }
        }
    }

    @Test fun systemAppsAreNotPinned() {
        // The package names of "built-in" Apps vary by device model: the task writes a capability, at run time the ones on this phone are found through standard Intents, and checks do not pin package names either
        val system = tasks.map { it.second }.filter { "built-in" in it.goal }
        assertTrue(system.isNotEmpty())
        system.forEach { t ->
            t.apps.forEach { assertTrue("${t.id}: a built-in App is written as {app:<capability>}, not a package name: $it", APP_TOKEN.matches(it)) }
            t.checks.filterIsInstance<Check.ScreenHas>().forEach { assertTrue("${t.id}: screen_has does not pin a package name", APP_TOKEN.matches(it.packageName)) }
            t.requires.forEach { assertFalse("${t.id}: a built-in App does not write installed:", it.startsWith("installed:")) }
        }
    }

    private companion object {
        val SUITES = setOf("skills", "memory")
        val APP_TOKEN = Regex("^\\{app:[a-z]+\\}$")
        /** The directory of web tasks. */
        const val WEB = "web"
    }

    @Test fun noLocalPaths() {
        val scanned = evalDir.walkTopDown().filter { it.isFile }.toList()
        assertTrue(scanned.size >= files.size)
        scanned.forEach { f ->
            assertFalse("${f.path} mentions a local path", f.readText().contains("/Users/"))
        }
    }
}
