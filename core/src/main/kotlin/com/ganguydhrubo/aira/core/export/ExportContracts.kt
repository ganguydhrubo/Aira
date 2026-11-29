package com.ganguydhrubo.aira.core.export

/**
 * The choice for one export: the conversation id, which message blocks are ticked, and the content options.
 * When [allSelected] is true [blocks] takes no part in the judgement (all selected by default); an empty set with [allSelected] false means nothing is wanted.
 */
data class ExportSelection(
    val conversationId: String,
    val blocks: Set<ExportBlockId> = emptySet(),
    val allSelected: Boolean = true,
)

@JvmInline
value class ExportBlockId(val value: String)

/** The stable id of a message block; a conversation is append-only, so after saving, the positions of turns and interjections never change again. */
object ExportIds {
    fun user(turn: Int) = ExportBlockId("u$turn")
    fun steer(turn: Int, index: Int) = ExportBlockId("m$turn-$index")
    fun answer(turn: Int) = ExportBlockId("r$turn")
    fun files(turn: Int) = ExportBlockId("f$turn")
}

enum class ExportKind { SingleFile, ZipBundle }

enum class ExportCapability {
    ToolSteps, Attachments, Screens, Timestamps, ModelName,
    Preview, Share, Paging, Streaming, Background, RequiresActivity,
}

/** The format the user sees; the same [id] can register several backend engines. */
data class ExportFormat(
    val id: String,
    val nameKey: String,
    val mime: String,
    val extension: String,
    val defaultKind: ExportKind = ExportKind.SingleFile,
)

data class ExportDescriptor(
    val id: String,
    val formatId: String,
    val extension: String,
    val mime: String,
    val kind: ExportKind,
    val capabilities: Set<ExportCapability> = emptySet(),
    val presentationKeys: Set<String> = emptySet(),
    val maxBlocksPerVolume: Int? = null,
)

data class ExportContent(
    val includeToolSteps: Boolean = false,
    val includeAttachments: Boolean = true,
    val includeScreens: Boolean = true,
    val includeTimestamps: Boolean = false,
    val includeModel: Boolean = false,
    val includeSystemPrompt: Boolean = false,
    val redaction: RedactionLevel = RedactionLevel.Secrets,
)

data class ExportPresentation(
    val theme: ExportTheme = ExportTheme.Auto,
    val pageSize: PageSize = PageSize.A4,
    val imageQuality: Int = 85,
)

enum class ExportTheme { Auto, Light, Dark }
enum class PageSize { A4, Letter }
enum class RedactionLevel { Secrets, SecretsAndPii }

data class ExportWarning(val code: String, val detail: String)

enum class AssetKind { Image, File, UserScreen }

/** A platform-independent asset source; opened by the app side's [ExportAssetReader]. */
sealed interface AssetRequest {
    data class Workspace(val path: String) : AssetRequest
    data class UserScreen(val screenId: String) : AssetRequest
    data class ContentUri(val uri: String) : AssetRequest
}

/** Carries only metadata, and does not put bytes into the AST. */
data class ExportAsset(
    val id: String,
    val kind: AssetKind,
    val fileName: String,
    val mime: String,
    val sizeBytes: Long,
    val request: AssetRequest,
)

data class QuotedText(val from: QuoteSource, val text: String)

enum class QuoteSource { User, Aira }

data class PageRef(val url: String, val title: String, val selection: String?)

data class ExportFileRef(
    val name: String,
    val sizeBytes: Long,
    val request: AssetRequest,
)

sealed interface AnswerOutcome {
    data object Succeeded : AnswerOutcome
    data class Unverified(val note: String?, val unconfirmed: List<String>) : AnswerOutcome
    data class Failed(val reason: String) : AnswerOutcome
    data class Cancelled(val summary: String?) : AnswerOutcome
}

data class ToolStep(
    val step: Int,
    val note: String?,
    val tool: String?,
    val argsJson: String?,
    val result: String?,
    val isError: Boolean,
    val durationMs: Long,
    val model: String?,
)

sealed interface ExportBlock {
    val id: ExportBlockId

    data class UserMessage(
        override val id: ExportBlockId,
        val text: String,
        val quote: QuotedText?,
        val page: PageRef?,
        val attachments: List<ExportAsset>,
        val screens: List<ExportAsset>,
        val atMs: Long?,
    ) : ExportBlock

    data class SteerMessage(
        override val id: ExportBlockId,
        val text: String,
        val interruptedText: String?,
        val finishedText: String?,
        val assets: List<ExportAsset> = emptyList(),
    ) : ExportBlock

    data class Answer(
        override val id: ExportBlockId,
        val markdown: String,
        val outcome: AnswerOutcome,
        val atMs: Long?,
        val model: String?,
        val toolSteps: List<ToolStep>,
        val files: List<ExportAsset>,
    ) : ExportBlock
}

data class ExportMeta(
    val conversationId: String,
    val title: String,
    val exportedAtMs: Long,
    val appVersion: String,
    val language: String,
)

data class ExportDocument(
    val meta: ExportMeta,
    val blocks: List<ExportBlock>,
    val assets: List<ExportAsset>,
    val warnings: List<ExportWarning> = emptyList(),
)
