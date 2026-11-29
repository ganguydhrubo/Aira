package com.ganguydhrubo.aira.core.learn.teach

import com.ganguydhrubo.aira.core.learn.skills.PersonalSkill
import kotlinx.coroutines.CancellationException

/**
 * Orchestration of one organising run: organise the skill and write it to the awaiting-confirmation list.
 *
 * If the user discards this demonstration during summarising, or has already started a new one, nothing is written - a draft the model has already returned must not land in the awaiting-confirmation list either,
 * otherwise a draft nobody claims would appear in the skill list. The disk write itself is checked once more against the session by the caller under the same lock,
 * and the two [current] checks here only discover "no need to go on" a bit earlier (a model call also costs money).
 */
object TeachSummary {
    sealed interface Outcome {
        /** The draft was written to the awaiting-confirmation list; [byModel] says whether the body was written by the model. */
        data class Drafted(val draftId: String, val skill: PersonalSkill, val byModel: Boolean) : Outcome

        /** This demonstration is still there, but no usable draft was organised. */
        data object Failed : Outcome

        /** The session was discarded or replaced by a new one, and nothing was written. */
        data object Abandoned : Outcome
    }

    /**
     * @param current whether this is still the current demonstration
     * @param build hand to the model or organise on this device
     * @param store write into the awaiting-confirmation list and record it in the session; it must return false when the session is no longer this one
     * @param newId the id of the new draft
     */
    suspend fun run(
        current: () -> Boolean,
        build: suspend () -> TeachDraft.Result?,
        store: (String, TeachDraft.Result) -> Boolean,
        newId: () -> String,
    ): Outcome {
        if (!current()) return Outcome.Abandoned
        val result = try {
            build()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (result == null) return if (current()) Outcome.Failed else Outcome.Abandoned
        if (!current()) return Outcome.Abandoned
        val id = newId()
        val stored = try {
            store(id, result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        return when {
            stored -> Outcome.Drafted(id, result.skill, result.byModel)
            current() -> Outcome.Failed
            else -> Outcome.Abandoned
        }
    }
}
