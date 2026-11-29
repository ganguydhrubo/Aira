package com.ganguydhrubo.aira.frontdesk

import com.ganguydhrubo.aira.core.frontdesk.DeskWords

/** For tests: accepts any original words and hands them over as they are (used when what is tested is not the checking). */
object AnyWords : DeskWords {
    override fun said(fragment: String): String = fragment
    override fun saidNow(fragment: String): String = fragment
}
