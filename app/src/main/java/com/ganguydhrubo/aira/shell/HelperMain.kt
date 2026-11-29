package com.ganguydhrubo.aira.shell

import com.ganguydhrubo.aira.cap.phone.shell.HelperProcess

/** The entry of the built-in helper process: the start command names this full name (see HelperHandoff.HELPER_CLASS); the implementation is in the phone capability. */
object HelperMain {
    @JvmStatic
    fun main(args: Array<String>) = HelperProcess.main(args)
}
