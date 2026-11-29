package com.ganguydhrubo.aira.proactive

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ganguydhrubo.aira.AiraApp
import com.ganguydhrubo.aira.R
import com.ganguydhrubo.aira.core.proactive.NoticeHints
import com.ganguydhrubo.aira.settings.FeatureFlags
import com.ganguydhrubo.aira.task.TaskService
import com.ganguydhrubo.aira.ui.components.GroupCard
import com.ganguydhrubo.aira.ui.components.ListRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Entry point for "worth a reminder": the count on the capsule comes from here; tapping the number on the capsule, or that row on the proactive page, writes those items as one message from Aira in a conversation ([openTalk]).
 * It does not call the model and does not trigger the notification's own tap or reply; what happens after it is written (the user replies, a task starts) is the same as in any other conversation.
 */
object NoticeHintList {
    /** Number not yet seen; 0 when the proactive switch is off, and the proactive feature is not even built (see [FeatureFlags.proactiveChanges]). Not timed, only follows changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun unseenCount(context: Context): Flow<Int> = FeatureFlags.get(context).proactiveChanges().flatMapLatest { on ->
        if (on) (context.applicationContext as AiraApp).proactive.hints.map { it.unseen } else flowOf(0)
    }.distinctUntilChanged()

    /**
     * The user opened the reminder: see [ProactiveRuntime.openHintTalk]. Returns the id of the reminder conversation (already set as current); null if there is nothing to open or an error occurred.
     * Call only where reminders are visible (the proactive feature is on then).
     */
    suspend fun openTalk(context: Context): String? = try {
        (context.applicationContext as AiraApp).proactive.openHintTalk()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "could not open the notice talk: ${e.javaClass.simpleName}")
        null
    }

    private const val TAG = "AiraNoticeHint"
}

/**
 * The row on the proactive page (an entry for when the capsule cannot show reminders: the switch is not "always show", or the person is inside Aira): "Worth a reminder (N)",
 * the two numbers below are the count seen and the count handled without being seen; tapping opens the same reminder conversation, opened inside Aira.
 */
@Composable
internal fun NoticeHintEntry(state: NoticeHints.State) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    GroupCard {
        ListRow(
            null, stringResource(R.string.notice_hint_entry, state.unseen),
            stringResource(R.string.notice_hint_feedback, state.seenTotal, state.dismissedUnseenTotal),
            first = true,
            onClick = {
                scope.launch {
                    val id = NoticeHintList.openTalk(context) ?: return@launch
                    runCatching { context.startActivity(TaskService.openAppIntent(context, id)) }
                }
            },
        )
    }
}
