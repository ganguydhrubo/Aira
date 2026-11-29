package com.ganguydhrubo.aira.task

import android.graphics.Bitmap
import com.ganguydhrubo.aira.chat.SharedFile
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.run.record.RunEvent
import com.ganguydhrubo.aira.core.remote.RemoteSteer
import com.ganguydhrubo.aira.takeover.Takeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/**
 * Messages the user inserts in the same conversation while a task is running: [Pending] just sent and not yet delivered to the task, [Received] the task's inbox has accepted it (handled at the next step),
 * [Joined] handed to the current task's model, [Next] the task has finished and it becomes the next thing, [Cancelled] a remote steer not used when the task stopped or finished, [Withdrawn] the user withdrew it.
 */
enum class SteerState { Pending, Received, Joined, Next, Cancelled, Withdrawn }

/** Steers not yet handed to the model (when the task ends they become the next thing, and when it stops they are voided). */
val SteerState.unconsumed: Boolean get() = this == SteerState.Pending || this == SteerState.Received

/**
 * [interrupted] is the text the user has already seen of the reply this steer cut off; [finished] is the reply already finished and shown before this steer was handed to the model.
 * Both are shown above the steer; null when absent.
 */
data class SteerNote(
    val id: String, val text: String, val state: SteerState, val interrupted: String? = null, val finished: String? = null,
    val remote: Boolean = false,
)

/** The computer sees only the destination of the messages it appended, not messages inserted on the phone or their text; a remote steer cannot be withdrawn (`RunInbox.withdrawSteer`), and [SteerState.Withdrawn] is only for exhaustiveness and is reported as not used. */
internal fun remoteSteers(notes: List<SteerNote>, finished: Boolean = false): List<RemoteSteer> = notes.filter { it.remote }.map {
    RemoteSteer(it.id, when (it.state) {
        SteerState.Pending, SteerState.Received -> if (finished) "not_applied" else "received"
        SteerState.Joined -> "joined"
        SteerState.Next, SteerState.Cancelled, SteerState.Withdrawn -> "not_applied"
    })
}

/**
 * Order in run events when steers are handed to the model: `reply_interrupted` ([interrupted]) or `reply_finished_before_steer` ([finished]) arrives first,
 * then the batch of steers follows one by one as `steer_received`, and that text is attached only to the first of them ([joined]).
 */
class SteerJoin {
    @Volatile private var cut: String? = null
    @Volatile private var done: String? = null

    fun interrupted(text: String) { cut = text }

    fun finished(text: String) { done = text }

    /** [id] has been handed to the model: mark it [SteerState.Joined], and attach the text just recorded if there is any (cleared once used). */
    fun joined(notes: List<SteerNote>, id: String): List<SteerNote> {
        val c = cut.also { cut = null }
        val d = done.also { done = null }
        return notes.map {
            if (it.id == id) it.copy(state = SteerState.Joined, interrupted = c ?: it.interrupted, finished = d ?: it.finished) else it
        }
    }
}

/** Display state of the in-process TaskCenter, held by the app container; the Service is only the host that writes into it. */
class TaskCenterState {
    val shownLock = Any()
    @Volatile var shownRun: TaskRun? = null

    val _runs = MutableStateFlow<List<TaskRun>>(emptyList())
    val runs: StateFlow<List<TaskRun>> = _runs.asStateFlow()
    val _activeConversations = MutableStateFlow<List<String>>(emptyList())
    val activeConversations: StateFlow<List<String>> = _activeConversations.asStateFlow()
    val _shownTask = MutableStateFlow<Pair<String, TaskState>?>(null)
    val shownTask: StateFlow<Pair<String, TaskState>?> = _shownTask.asStateFlow()
    fun run(conversationId: String): TaskRun? = _runs.value.firstOrNull { it.conversationId == conversationId }
    fun show(conversationId: String) { run(conversationId)?.show() }

    @Volatile var secondDisplayFailed = false
    val _parallelLimit = MutableStateFlow(ParallelLimit(1, null))
    val parallelLimit: StateFlow<ParallelLimit> = _parallelLimit.asStateFlow()
    fun markSecondDisplayFailed() {
        secondDisplayFailed = true
        _parallelLimit.value = ParallelLimit(1, ParallelCapability.SECOND_DISPLAY_FAILED)
    }

    val _state = MutableStateFlow<TaskState>(TaskState.Idle)
    val state: StateFlow<TaskState> = _state.asStateFlow()
    val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    val _takeoverStage = MutableStateFlow(Takeover.Stage.None)
    val takeoverStage: StateFlow<Takeover.Stage> = _takeoverStage.asStateFlow()
    val _conversationId = MutableStateFlow<String?>(null)
    val conversationId: StateFlow<String?> = _conversationId.asStateFlow()
    val _runId = MutableStateFlow<String?>(null)
    val _sharedFiles = MutableStateFlow<List<SharedFile>>(emptyList())
    val sharedFiles: StateFlow<List<SharedFile>> = _sharedFiles.asStateFlow()
    /** Audio generated so far by the displayed task; saved into the conversation with this turn when it ends. */
    val _audios = MutableStateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedAudio>>(emptyList())
    val audios: StateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedAudio>> = _audios.asStateFlow()
    /** Images generated so far by the displayed task; saved into the conversation with this turn when it ends. */
    val _photos = MutableStateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedPhoto>>(emptyList())
    val photos: StateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedPhoto>> = _photos.asStateFlow()
    /** Videos generated so far by the displayed task; saved into the conversation with this turn when it ends. */
    val _videos = MutableStateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedVideo>>(emptyList())
    val videos: StateFlow<List<com.ganguydhrubo.aira.core.chat.GeneratedVideo>> = _videos.asStateFlow()
    val _endedRunId = MutableStateFlow<String?>(null)
    val endedRunId: StateFlow<String?> = _endedRunId.asStateFlow()
    val _endedRunIds = MutableStateFlow<Map<String, String?>>(emptyMap())
    val endedRunIds: StateFlow<Map<String, String?>> = _endedRunIds.asStateFlow()
    /** Activity of the displayed task so far (what was actually done, from the run events). */
    val _activities = MutableStateFlow<List<RunEvent.Activity>>(emptyList())
    val activities: StateFlow<List<RunEvent.Activity>> = _activities.asStateFlow()
    /** Steers received by the displayed task and where they went. */
    val _steers = MutableStateFlow<List<SteerNote>>(emptyList())
    val steers: StateFlow<List<SteerNote>> = _steers.asStateFlow()
    /** Runs (run IDs) that are writing their account after a stop; removed once it is written into the conversation or cannot be written. */
    val _summarizing = MutableStateFlow<Set<String>>(emptySet())
    val summarizing: StateFlow<Set<String>> = _summarizing.asStateFlow()
    val _frames = MutableStateFlow<Bitmap?>(null)
    val frames: StateFlow<Bitmap?> = _frames.asStateFlow()
    /** Input port of the displayed task's small window: present only when a virtual screen has been built and the "direct operation" switch is on; back to null once the screen is released. */
    val _pipInput = MutableStateFlow<com.ganguydhrubo.aira.cap.phone.display.PipInput?>(null)
    val pipInput: StateFlow<com.ganguydhrubo.aira.cap.phone.display.PipInput?> = _pipInput.asStateFlow()
    /** Whether the user has restored the sound of the displayed task's small-window target: the button shows "Restore sound" or "Mute" accordingly. */
    val _pipSoundOn = MutableStateFlow(false)
    val pipSoundOn: StateFlow<Boolean> = _pipSoundOn.asStateFlow()
}

/** The conversation of the task that has a virtual screen (or has the web open) right now; not followed when nobody is looking. The task card on the call page uses this to show "View screen". */
@OptIn(ExperimentalCoroutinesApi::class)
fun TaskCenterState.screenConversations(scope: CoroutineScope): StateFlow<Set<String>> =
    runs.flatMapLatest { list ->
        if (list.isEmpty()) flowOf(emptySet())
        else combine(list.map { run ->
            combine(run.displayId, run.webOpen) { display, web -> run.conversationId.takeIf { display >= 0 || web } }
        }) { ids -> ids.filterNotNull().toSet() }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptySet())
