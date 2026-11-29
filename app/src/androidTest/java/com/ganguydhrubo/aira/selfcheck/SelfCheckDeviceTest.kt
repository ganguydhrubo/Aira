package com.ganguydhrubo.aira.selfcheck

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.about.Diagnostics
import com.ganguydhrubo.aira.cap.phone.PhoneServices
import com.ganguydhrubo.aira.cap.phone.a11y.DeviceSupport
import com.ganguydhrubo.aira.core.selfcheck.CheckStatus
import com.ganguydhrubo.aira.core.selfcheck.SelfCheckReport
import com.ganguydhrubo.aira.core.selfcheck.SelfCheckRunner
import com.ganguydhrubo.aira.core.selfcheck.SelfCheckState
import com.ganguydhrubo.aira.settings.SystemStatusMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On a real device: run the compatibility self-check through completely, using the same [AndroidSelfCheck] as tapping "Start self-check" in settings.
 * Needs the built-in helper running and Aira's accessibility on; the report is printed to logcat (tag AiraSelfCheck). By default it only requires the run to finish and every item to have a conclusion;
 * with `-e selfcheck.strict true` it also requires that no item fails.
 */
@RunWith(AndroidJUnit4::class)
class SelfCheckDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val strict = InstrumentationRegistry.getArguments().getString("selfcheck.strict") == "true"

    @Test
    fun wholeSelfCheckCompletes() = runBlocking<Unit> {
        // Like other real-device tests, first take hold of the shared helper connection, and prompt accessibility to rebind (the system force-stops the app when the test starts)
        DeviceSupport.shell()
        DeviceSupport.service()
        val monitor = SystemStatusMonitor(context, PhoneServices.of(context).shellControl)
        val runner = SelfCheckRunner(AndroidSelfCheck(context) { monitor.refresh(); monitor.status.value })
        val s = withContext(Dispatchers.Default) { runner.run() }
        val report = SelfCheckReport.render(s, Diagnostics::sanitize)
        report.lines().forEach { Log.i(TAG, it) }

        assertEquals(SelfCheckState.Phase.Done, s.phase)
        assertTrue(report, s.results.all { it.status.final })
        assertTrue(report, s.elapsedMs < SelfCheckRunner.TOTAL_BUDGET_MS + 30_000)
        if (strict) assertTrue(report, s.results.none { it.status == CheckStatus.Fail })
    }

    private companion object {
        const val TAG = "AiraSelfCheck"
    }
}
