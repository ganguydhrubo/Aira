package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.agent.TaskStage
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.assembly.knownTools
import com.ganguydhrubo.aira.core.run.RunOrigin
import com.ganguydhrubo.aira.i18n.tr
import com.ganguydhrubo.aira.ui.ToolLabels

private val tools by lazy { knownTools() }
private val labels by lazy { ToolLabels(tools) }

/** When collapsed, show first what needs the user's attention; while running, show the current major stage. */
internal fun taskChip(origin: RunOrigin, state: TaskState, stage: TaskStage? = null): String? {
    if (origin != RunOrigin.Ui) return null
    val label = when (state) {
        is TaskState.WaitingConfirmation -> R.string.chat_wait_approval
        is TaskState.WaitingInput -> R.string.chat_wait_answer
        is TaskState.WaitingTakeover -> R.string.chip_take_over
        is TaskState.Held -> when {
            state.reason.queued -> return null
            state.reason == TaskGate.LOCKED -> R.string.task_wait_unlock
            state.reason.needsYou -> R.string.screens_needs_you
            else -> R.string.chat_paused
        }
        TaskState.Idle, is TaskState.Terminal -> return null
        is TaskState.Running -> return stage?.compact ?: tr(
            if (state.step <= 1) R.string.runtime_preparing else R.string.task_running)
    }
    return tr(label)
}

/** So the current action is understandable when the card is expanded even without narration; while waiting for the model do not reuse the previous step's tool name. */
internal fun chipDetail(state: TaskState.Running, stage: TaskStage? = null): String {
    if (stage != null) return "${stage.ordinal} · ${stage.detail}"
    val tool = state.tool
    return when {
        state.progress != null || state.step == 0 -> TaskService.describe(state).second
        tool == null -> tr(R.string.chip_thinking)
        else -> tr(R.string.task_step_note, state.step, state.narration?.takeIf { it.isNotBlank() }
            ?: state.reason?.takeIf { it.isNotBlank() } ?: tools[tool]?.let { labels.label(tool) } ?: tr(R.string.task_running))
    }
}
