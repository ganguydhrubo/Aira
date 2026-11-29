package com.ganguydhrubo.aira.voice

import android.Manifest
import android.content.pm.PackageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When a recognition service says "no permission", who lacks it: only when all three things are certain is it said to be the recognition service. */
class SpeechServiceMicTest {
    private val mic = Manifest.permission.RECORD_AUDIO
    private val granted = PackageInfo.REQUESTED_PERMISSION_GRANTED

    // Requested but not granted, requested and granted, not requested, not fully readable: can be told apart
    @Test fun readsTheRecordPermissionOfAnotherApp() {
        assertEquals(ServiceMic.Missing, SpeechServiceMic.of(arrayOf("a.b.OTHER", mic), intArrayOf(granted, 0)))
        assertEquals(ServiceMic.Granted, SpeechServiceMic.of(arrayOf("a.b.OTHER", mic), intArrayOf(0, granted)))
        // The flags contain other bits (such as "never ask again"), and only the "granted or not" bit is looked at
        assertEquals(ServiceMic.Granted, SpeechServiceMic.of(arrayOf(mic), intArrayOf(granted or 1)))
        assertEquals(ServiceMic.Missing, SpeechServiceMic.of(arrayOf(mic), intArrayOf(1)))
        assertEquals(ServiceMic.NotRequested, SpeechServiceMic.of(arrayOf("a.b.OTHER"), intArrayOf(granted)))
        assertEquals(ServiceMic.NotRequested, SpeechServiceMic.of(null, null))
        assertEquals(ServiceMic.NotRequested, SpeechServiceMic.of(emptyArray(), intArrayOf()))
        // Requested, but the flags cannot be read or do not match: no conclusion is drawn
        assertEquals(ServiceMic.Unknown, SpeechServiceMic.of(arrayOf(mic), null))
        assertEquals(ServiceMic.Unknown, SpeechServiceMic.of(arrayOf("a.b.OTHER", mic), intArrayOf(granted)))
    }

    // Which service was used this time: the one named is it; if none was named, the system's default is looked at; on-device recognition cannot be identified. The "first registered one" is not used to guess
    @Test fun theServiceInUseIsTheNamedOneOrTheSystemDefaultNeverAGuess() {
        assertEquals("a.named", SpeechServiceMic.used("a.named", onDevice = false) { "a.default" })
        assertEquals("a.default", SpeechServiceMic.used(null, onDevice = false) { "a.default" })
        assertNull(SpeechServiceMic.used(null, onDevice = false) { null })
        assertNull(SpeechServiceMic.used(null, onDevice = true) { "a.default" })
        assertNull(SpeechServiceMic.used("a.named", onDevice = true) { "a.default" })
    }

    // Only when all three are certain is the recognition service concluded to lack the recording permission; if any one is uncertain nothing is said
    @Test fun onlyAConfirmedMissingPermissionNamesTheService() {
        val asked = mutableListOf<String>()
        fun missing(self: Boolean, pkg: String?, state: ServiceMic) =
            SpeechServiceMic.missing(self, pkg, { asked += it; state }, { "name of $it" })
        assertEquals(SpeechServiceTarget("a.svc", "name of a.svc"), missing(true, "a.svc", ServiceMic.Missing))
        // It has the permission, did not request it, or cannot be found out: the original wording
        assertNull(missing(true, "a.svc", ServiceMic.Granted))
        assertNull(missing(true, "a.svc", ServiceMic.NotRequested))
        assertNull(missing(true, "a.svc", ServiceMic.Unknown))
        // The service cannot be identified: no query and nothing said
        asked.clear()
        assertNull(missing(true, null, ServiceMic.Missing))
        assertNull(missing(true, " ", ServiceMic.Missing))
        // Aira itself has no recording permission: solve its own first and do not blame others
        assertNull(missing(false, "a.svc", ServiceMic.Missing))
        assertEquals(emptyList<String>(), asked)
    }

    // The name was chosen by the other app itself: keep only one line and shorten it
    @Test fun theLabelIsFlattenedAndCapped() {
        assertEquals("System Voice Engine", SpeechServiceMic.clean("  System\nVoice\t Engine "))
        assertEquals(40, SpeechServiceMic.clean("x".repeat(200)).length)
        assertEquals("", SpeechServiceMic.clean(" \n "))
    }
}
