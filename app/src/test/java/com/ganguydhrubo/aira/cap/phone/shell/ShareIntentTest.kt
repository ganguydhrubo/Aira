package com.ganguydhrubo.aira.cap.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareIntentTest {
    private val text = "see you at 7 tomorrow; \"ok\" && echo hi"

    @Test fun singleShareScreenIsNamedDirectly() {
        assertEquals(
            listOf("am", "start", "--display", "7", "-a", "android.intent.action.SEND", "-t", "text/plain",
                "--es", "android.intent.extra.TEXT", text, "-n", "com.example.chat/.ShareActivity"),
            ShareIntent.amArgs(7, "com.example.chat", text, "com.example.chat/.ShareActivity"),
        )
    }

    @Test fun severalShareScreensOnlyLimitThePackage() {
        val args = ShareIntent.amArgs(7, "com.example.chat", text, null)
        assertEquals(listOf("-p", "com.example.chat"), args.takeLast(2))
        // The text is one argument as it is, and is not split by shell
        assertEquals(text, args[args.indexOf("android.intent.extra.TEXT") + 1])
    }
}
