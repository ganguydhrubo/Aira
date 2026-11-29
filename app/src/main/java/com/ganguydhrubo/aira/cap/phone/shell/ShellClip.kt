package com.ganguydhrubo.aira.cap.phone.shell

/**
 * Judgement for swapping the clipboard out and restoring it, touching no system clipboard, which makes unit tests easy.
 * Reading the clipboard may be silently blocked by the system: the content obtained is empty, but "whether there is content" and "content description" show there is. Then "was empty"
 * cannot be told from "has content but cannot be seen", so it is always treated as unreadable, and must not be taken as empty and cleared or overwritten.
 */
internal object ShellClip {
    enum class Read {
        /** Really empty (content, presence and description all say none). */
        Empty,
        /** Content was read. */
        Has,
        /** There is content but it cannot be read. */
        Unreadable,
    }

    fun read(clipPresent: Boolean, hasPrimaryClip: Boolean, descriptionPresent: Boolean): Read = when {
        clipPresent -> Read.Has
        hasPrimaryClip || descriptionPresent -> Read.Unreadable
        else -> Read.Empty
    }

    /** What the clipboard looks like now before restoring. */
    enum class Now { Ours, Empty, Other, Unreadable }

    enum class Restore {
        /** Put the user's original back. */
        PutBack,
        /** It was empty to begin with: clear Aira's. */
        Clear,
        /** Leave it alone: the user copied something else meanwhile, or it cannot be read now. */
        Leave,
    }

    /**
     * [priorEmpty] true means what was read before swapping out was really empty (an unreadable case is never swapped out at all).
     * If the clipboard was cleared by someone else (for example the system auto-clears it on a timer) while the original had content, it is also put back: an empty clipboard is not something the user newly copied,
     * putting it back does not overwrite the user's content; not putting it back would lose the user's original.
     */
    fun restore(priorEmpty: Boolean, now: Now): Restore = when (now) {
        Now.Ours -> if (priorEmpty) Restore.Clear else Restore.PutBack
        Now.Empty -> if (priorEmpty) Restore.Leave else Restore.PutBack
        Now.Other, Now.Unreadable -> Restore.Leave
    }
}
