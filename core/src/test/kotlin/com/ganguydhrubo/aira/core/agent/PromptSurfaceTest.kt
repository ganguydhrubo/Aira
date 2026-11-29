package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.cap.root.RootPort
import com.ganguydhrubo.aira.core.cap.root.RootRun
import com.ganguydhrubo.aira.core.learn.knowledge.GuideCatalog
import com.ganguydhrubo.aira.core.learn.memory.MemoryItem
import com.ganguydhrubo.aira.core.learn.memory.MemoryPersistence
import com.ganguydhrubo.aira.core.learn.memory.MemoryStore
import com.ganguydhrubo.aira.core.learn.memory.UserUtterances
import com.ganguydhrubo.aira.core.model.ModelReply
import com.ganguydhrubo.aira.core.model.Part
import com.ganguydhrubo.aira.core.model.StopReason
import com.ganguydhrubo.aira.core.cap.sandbox.FakeSandbox
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxStatus
import com.ganguydhrubo.aira.core.testing.PromptSurface
import com.ganguydhrubo.aira.core.tool.FakeScreen
import com.ganguydhrubo.aira.core.tool.ToolDispatcher
import com.ganguydhrubo.aira.core.screen.vision.JvmTestImageOps
import com.ganguydhrubo.aira.core.screen.vision.VisionService
import com.ganguydhrubo.aira.core.screen.vision.says
import com.ganguydhrubo.aira.core.cap.web.FakeWebPort
import kotlinx.coroutines.runBlocking
import org.junit.Test
import com.ganguydhrubo.aira.core.assembly.toolDispatcher
import com.ganguydhrubo.aira.core.learn.knowledge.KnowledgeStore

/**
 * The whole prompt surface the model can see: the full system prompt of each capability combination, the definition of each tool (name, description, parameter schema),
 * and the prompts of the internal roles. The golden is in core/src/test/resources/prompt-surface/; it must be verbatim identical before and after a refactor.
 * Regenerate: ./gradlew :core:test --tests '*PromptSurface*' -PupdateSnapshots
 */
class PromptSurfaceTest {
    private class Mem : MemoryPersistence {
        override fun load(): List<MemoryItem> = emptyList()
        override fun save(items: List<MemoryItem>) {}
    }

    private class Combo(val tools: () -> ToolDispatcher, val flags: SpeedFlags = SpeedFlags.OFF, val memory: MemoryStore? = null)

    private val bundled = KnowledgeStore(KnowledgeStore.loadBundled())
    private val LAYERS = linkedMapOf("chat" to emptyList(), "phone" to listOf("phone"), "web" to listOf("web"), "all" to listOf("phone", "web", "sandbox"))
    private val combos: Map<String, Combo> = linkedMapOf(
        "phone" to Combo({ toolDispatcher(FakeScreen()) }),
        "phone-inline-batch" to Combo({ toolDispatcher(FakeScreen(), inlineScreen = true) }, SpeedFlags(inlineScreen = true, batchSteps = true)),
        "phone-web" to Combo({ toolDispatcher(FakeScreen(), web = FakeWebPort()) }),
        "phone-sandbox-offline" to Combo({ toolDispatcher(FakeScreen(), sandbox = FakeSandbox(), workspace = { "w" }) }),
        "phone-web-sandbox-online" to Combo({
            toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(SandboxStatus.Ready(network = true)), workspace = { "w" })
        }),
        "phone-sandbox-preparing" to Combo({ toolDispatcher(FakeScreen(), sandbox = FakeSandbox(SandboxStatus.NotInstalled), workspace = { "w" }) }),
        // The user turned on root commands on a rooted phone
        "phone-root" to Combo({ toolDispatcher(FakeScreen(), root = object : RootPort {
            override suspend fun run(command: String, timeoutMs: Long): RootRun = RootRun.Unavailable
        }) }),
        "everything" to MemoryStore(Mem(), clock = { 1L }, ids = { "m" }).let { mem ->
            Combo({
                toolDispatcher(
                    FakeScreen(), visionEnabled = true, skills = GuideCatalog.loadBundled(), vision = VisionService(says(), JvmTestImageOps),
                    web = FakeWebPort(), inlineScreen = true, deepLinks = true,
                    memory = mem, utterances = UserUtterances(), sandbox = FakeSandbox(SandboxStatus.Ready(network = false)), workspace = { "w" },
                    personalSkills = com.ganguydhrubo.aira.core.learn.skills.InMemoryPersonalSkills(),
                    // A child task and the record of earlier turns: history_read exists only when an earlier turn has a recorded run
                    runSpec = com.ganguydhrubo.aira.core.run.RunSpec(com.ganguydhrubo.aira.core.run.RunId("t"), "t", "thread",
                        priorTurns = listOf(Turn("Earlier", "OK", "succeeded", runId = "r1"))),
                    childHost = com.ganguydhrubo.aira.core.run.ChildRunHost { spec, _ ->
                        com.ganguydhrubo.aira.core.run.ChildResult(spec.id, com.ganguydhrubo.aira.core.run.ChildPhase.Completed, "") },
                    runRecords = NoRecords,
                )
            }, SpeedFlags(inlineScreen = true, batchSteps = true, deepLinks = true), mem)
        },
    )

    /** When [open], the previous turn used three groups: all expanded at the start (those this task offers); otherwise all collapsed, with only the entries. */
    private fun offered(c: Combo, open: Boolean = true): FakeRequestCapture = runBlocking {
        val m = FakeRequestCapture()
        AgentLoop(m, c.tools(), SystemPrompt.identity(), flags = c.flags, memory = c.memory)
            .run("t", if (open) listOf(Turn("Earlier", "OK", "succeeded", groups = listOf("phone", "web", "sandbox"))) else emptyList())
        m
    }

    /** The system prompt with every group expanded for each combination (for how it looks when collapsed see layeredSurfaces). */
    @Test fun systemPromptPerCombination() {
        for ((name, c) in combos) {
            val m = offered(c)
            PromptSurface.check("system/$name", PromptSurface.system(m.system!!, m.tools))
        }
    }

    @Test fun toolDefinitions() {
        // A tool of the same name may have several definitions depending on how many screens this task has (one more surface parameter), and an entry tool has a short description when collapsed: list every kind
        val all = combos.values.flatMap { offered(it).tools + offered(it, open = false).tools }
            .distinctBy { it.name + it.description + it.parametersJsonSchema }.sortedBy { it.name }
        PromptSurface.check("tools", PromptSurface.tools(all))
    }

    /**
     * The full picture of the first request in each situation after layering (system prompt + the full text of each tool's definition), with combinations the same as everything, and no confirmation tool by the product path:
     * chat is chat only (all collapsed), phone / web have that group used in the previous turn (expanded at the start), and all has all three groups expanded. The sizes are written separately into layers/sizes.
     */
    @Test fun layeredSurfaces() {
        val c = combos.getValue("everything")
        val sizes = StringBuilder()
        for ((name, groups) in LAYERS) {
            val m = FakeRequestCapture()
            val prior = if (groups.isEmpty()) emptyList() else listOf(Turn("Earlier", "OK", "succeeded", groups = groups))
            runBlocking { AgentLoop(m, c.tools(), SystemPrompt.identity(), flags = c.flags, memory = c.memory, confirmations = null).run("t", prior) }
            PromptSurface.check("layers/$name", PromptSurface.layer(m.system!!, m.tools))
            val system = m.system!!.toByteArray().size
            val tools = m.tools.sumOf { (it.name + it.description + it.parametersJsonSchema).toByteArray().size }
            val tokens = TokenEstimate.of(listOf(com.ganguydhrubo.aira.core.model.Message(com.ganguydhrubo.aira.core.model.Role.User,
                listOf(Part.Text(m.system!! + m.tools.joinToString("") { it.name + it.description + it.parametersJsonSchema })), com.ganguydhrubo.aira.core.model.Author.Aira)))
            sizes.appendLine("$name: system $system bytes, ${m.tools.size} tools $tools bytes, total ${system + tools} bytes, ~$tokens tokens")
        }
        print(sizes)
        PromptSurface.check("layers/sizes", sizes.toString())
    }

    @Test fun rolePrompts() {
        PromptSurface.check("roles", PromptSurface.roles())
    }

    /** The persona layer: the full text of the fixed head and tail and the body, so a review can see directly where the difference is. When there is no persona the other goldens are unaffected. */
    @Test fun personaLayer() {
        PromptSurface.check("persona/layer", com.ganguydhrubo.aira.core.prompt.PersonaPrompt.layer("Test persona", "Lead with the answer, then expand; use fewer exclamation marks.")!!)
    }

    /** The few paragraphs the model sees more of, or sees differently, after the nickname is changed: the identity paragraph, the note "Aira is the name of the App", and the fixed head of the persona layer. */
    @Test fun personaRenamed() {
        val identity = SystemPrompt.identity("Kaguya").substringBefore("\n\nPrinciples:")
        val layer = com.ganguydhrubo.aira.core.prompt.PersonaPrompt.layer("Test persona", "Lead with the answer.", assistant = "Kaguya")!!.substringBefore("\n\nWhat the persona may change")
        PromptSurface.check("persona/renamed", identity + "\n\n---\n\n" + layer)
    }

    /** The persona layer with options: the fixed head and tail + the sentences of the options + what the user wrote. */
    @Test fun personaLayerWithOptions() {
        val style = com.ganguydhrubo.aira.core.prompt.PersonaStyle(
            base = com.ganguydhrubo.aira.core.prompt.PersonaStyle.Base.Crisp,
            emoji = com.ganguydhrubo.aira.core.prompt.PersonaStyle.Level.Less,
            length = com.ganguydhrubo.aira.core.prompt.PersonaStyle.Level.Less,
            progress = com.ganguydhrubo.aira.core.prompt.PersonaStyle.Level.Less,
        )
        PromptSurface.check("persona/layer-options", com.ganguydhrubo.aira.core.prompt.PersonaPrompt.layer("Test persona", "Lead with the answer, then expand; use fewer exclamation marks.", style)!!)
    }

    @Test fun feedbackFromTools() {
        PromptSurface.check("feedback-tools", runBlocking { PromptSurfaceFeedback.tools() })
    }

    @Test fun feedbackFromLoop() {
        PromptSurface.check("feedback-loop", PromptSurfaceFeedback.loop())
    }

    private object NoRecords : com.ganguydhrubo.aira.core.run.record.RunRecords {
        override suspend fun summary(runId: String): com.ganguydhrubo.aira.core.run.record.RunSummary? = null
        override suspend fun events(runId: String) = emptyList<com.ganguydhrubo.aira.core.run.record.RunEvent>()
    }

    /** Reply with only a finish: records the system prompt and tools of the request made at the start of work. */
    private class FakeRequestCapture : com.ganguydhrubo.aira.core.model.ChatModel {
        override val capabilities = com.ganguydhrubo.aira.core.model.Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        var system: String? = null
        var tools: List<com.ganguydhrubo.aira.core.model.ToolSpec> = emptyList()
        override suspend fun complete(system: String, messages: List<com.ganguydhrubo.aira.core.model.Message>, tools: List<com.ganguydhrubo.aira.core.model.ToolSpec>): ModelReply {
            if (this.system == null) { this.system = system; this.tools = tools }
            return com.ganguydhrubo.aira.core.testing.answerReply("ok")
        }
    }
}
