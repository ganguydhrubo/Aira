package com.ganguydhrubo.aira.cap.sandbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxPathContract
import com.ganguydhrubo.aira.core.cap.sandbox.SandboxPort
import org.junit.runner.RunWith
import java.io.File

/** The path rule contract runs on a real device's file system (symbolic links and canonicalFile behave by Android). */
@RunWith(AndroidJUnit4::class)
class AndroidSandboxPathContractDeviceTest : SandboxPathContract() {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    override fun sandbox(): SandboxPort = AndroidSandbox(context, SandboxState(context))
    override fun outsideDir(): File = File(context.filesDir, "contract-outside").apply { mkdirs() }
}
