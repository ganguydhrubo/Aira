package com.ganguydhrubo.aira.shell

import androidx.annotation.Keep
import com.ganguydhrubo.aira.cap.phone.shell.ScreenInspect

/**
 * The entry for read-only screen reading: the command of the computer-side CLI (`aira screen`) names this full name, and it is not renamed by internal refactors; the implementation is in the phone capability.
 * `CLASSPATH=<base.apk> app_process /system/bin com.ganguydhrubo.aira.shell.ScreenInspectMain`
 */
@Keep
object ScreenInspectMain {
    @JvmStatic
    fun main(args: Array<String>) = ScreenInspect.main(args)
}
