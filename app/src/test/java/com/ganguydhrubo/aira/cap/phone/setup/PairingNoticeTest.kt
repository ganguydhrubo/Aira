package com.ganguydhrubo.aira.cap.phone.setup

import android.app.NotificationManager
import org.junit.Rule
import com.ganguydhrubo.aira.i18n.PlainTexts
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellFailure
import com.ganguydhrubo.aira.core.device.shell.BuiltinShellStatus
import com.ganguydhrubo.aira.core.device.shell.PairingChannelHealth
import com.ganguydhrubo.aira.core.device.shell.PairingDiscovery
import com.ganguydhrubo.aira.core.device.shell.PairingScreen
import com.ganguydhrubo.aira.core.device.shell.PairingScreenReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingNoticeTest {
    @get:Rule val texts = PlainTexts()

    /** The input field pops up only once the pairing window is found; while still searching one is quietly placed first (sent before the background is frozen), and when not searching nothing is sent. */
    @Test
    fun codeEntryPopsOnceThePairingWindowIsFoundAndWaitsQuietlyBefore() {
        assertEquals(PairingNotice.EnterCode(null, quiet = true), PairingNotice.of(BuiltinShellStatus.NotPaired, PairingDiscovery.Searching))
        assertEquals(PairingNotice.EnterCode(null, quiet = true), PairingNotice.of(BuiltinShellStatus.WirelessDebuggingOff, PairingDiscovery.Searching))
        assertNull(PairingNotice.of(BuiltinShellStatus.NotPaired, PairingDiscovery.Idle))
        assertEquals(PairingNotice.EnterCode(37001), PairingNotice.of(BuiltinShellStatus.NotPaired, PairingDiscovery.Found(37001)))
    }

    /** The quietly prepared one: sent at once even with accessibility on (it must go out before freezing), and no reminders afterwards. */
    @Test
    fun quietEntryIsPostedAtOnceAndNeverRealerts() {
        val quiet = PairingNotice.EnterCode(null, quiet = true)
        assertEquals(0L, PairingNotice.delayBefore(quiet, autoRead = true))
        assertNull(PairingNotice.realertAfter(quiet, 0))
    }

    @Test
    fun enterCodeThenPairingThenSuccess() {
        val found = PairingDiscovery.Found(1)
        assertEquals(PairingNotice.EnterCode(1), PairingNotice.of(BuiltinShellStatus.NotPaired, found))
        assertEquals(PairingNotice.Working, PairingNotice.of(BuiltinShellStatus.Connecting, found))
        assertEquals(PairingNotice.Done, PairingNotice.of(BuiltinShellStatus.Running, PairingDiscovery.Idle))
    }

    @Test
    fun pairingFailuresKeepTheInputWithHowToRetry() {
        assertEquals(
            PairingNotice.EnterCode(5, "Wrong or expired code: in the pairing window, tap “Pair device with pairing code” again to get a new code, then enter it again"),
            PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.WrongCode), PairingDiscovery.Found(5)),
        )
        // When the window closes (the pairing window cannot be found) the input field is kept, with the same advice
        val closed = PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.PairingWindowClosed), PairingDiscovery.Searching)
        closed as PairingNotice.EnterCode
        assertNull(closed.port)
        assertTrue(closed.error!!.endsWith("to get a new code, then enter it again"))
        // A failure after pairing asks the user to go back to Aira
        assertEquals(
            PairingNotice.Problem("Connected, but couldn’t get ready"),
            PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.HelperStartFailed), PairingDiscovery.Found(5)),
        )
    }

    /** Pairing invalid: the guide page has the user re-pair, and once the pairing window is found it gives an input field as when not paired, and while still searching likewise prepares one quietly; when not searching it still asks the user to go back to Aira. */
    @Test
    fun revokedPairingGetsTheInputOnceThePairingWindowIsFound() {
        val revoked = BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked)
        assertEquals(PairingNotice.EnterCode(37001), PairingNotice.of(revoked, PairingDiscovery.Found(37001)))
        assertEquals(PairingNotice.EnterCode(null, quiet = true), PairingNotice.of(revoked, PairingDiscovery.Searching))
        assertEquals(PairingNotice.Problem("Pairing expired"), PairingNotice.of(revoked, PairingDiscovery.Idle))
        // The helper started by the USB start command stopped: no input field even while looking for the pairing window
        assertEquals(
            PairingNotice.Problem("Phone helper stopped"),
            PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped), PairingDiscovery.Searching),
        )
        // The helper started by the USB start command stopped and the command has to be run once more: no input field even when the pairing window is found
        assertEquals(
            PairingNotice.Problem("Phone helper stopped"),
            PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped), PairingDiscovery.Found(37001)),
        )
    }

    /** When the pairing window is found, whether the notification gives an input field and whether accessibility tries after reading the code (PairingScreen.attempt) are consistent for every state. */
    @Test
    fun codeInputMatchesWhatAutoReadWouldTry() {
        val reading = PairingScreenReading("123456", null)
        val statuses = listOf(
            BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff, BuiltinShellStatus.Connecting, BuiltinShellStatus.Running,
        ) + BuiltinShellFailure.entries.map { BuiltinShellStatus.Failed(it) }
        statuses.forEach { s ->
            val input = PairingNotice.of(s, PairingDiscovery.Found(5)) is PairingNotice.EnterCode
            assertEquals(s.toString(), PairingScreen.attempt(reading, portFound = true, s, emptySet()) != null, input)
        }
    }

    @Test
    fun codeEntryPopsAtOnceWithoutAccessibilityAndWaitsForAutoRead() {
        val enter = PairingNotice.EnterCode(5)
        assertEquals(0L, PairingNotice.delayBefore(enter, autoRead = false))
        assertEquals(PairingNotice.AUTO_READ_GRACE_MS, PairingNotice.delayBefore(enter, autoRead = true))
        assertEquals(0L, PairingNotice.delayBefore(PairingNotice.Working, autoRead = true))
    }

    @Test
    fun realertsAreCappedAtThree() {
        val enter = PairingNotice.EnterCode(5)
        val waits = generateSequence(0) { it + 1 }.map { PairingNotice.realertAfter(enter, it) }.takeWhile { it != null }.toList()
        assertEquals(3, waits.size)
        assertEquals(PairingNotice.MAX_REALERTS, waits.size)
        // The later the longer the gap
        assertEquals(waits.filterNotNull().sorted(), waits)
        // The prompt after a wrong entry is also reminded again; other states are not reminded
        assertEquals(PairingNotice.REALERT_MS[0], PairingNotice.realertAfter(PairingNotice.EnterCode(5, "x"), 0))
        listOf(PairingNotice.Working, PairingNotice.Done, PairingNotice.Problem("x")).forEach { assertNull(PairingNotice.realertAfter(it, 0)) }
    }

    @Test
    fun aSubmittedCodeShowsPairingUntilThePairingStarts() {
        val revoked = BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked)
        // A code was entered and pairing has not started: not computed from the state before the code was entered, and no end either (the same when the helper was already running, since the state changes again after pairing starts)
        assertEquals(PairingNotice.Working to false, PairingNotice.follow(revoked, PairingDiscovery.Searching, repairing = false, submitted = true))
        assertEquals(PairingNotice.Working to false, PairingNotice.follow(BuiltinShellStatus.Running, PairingDiscovery.Searching, repairing = false, submitted = true))
        // When no code was entered compute by state as usual
        assertEquals(PairingNotice.Problem("Pairing expired") to false, PairingNotice.follow(revoked, PairingDiscovery.Idle, repairing = false, submitted = false))
    }

    @Test
    fun followingEndsOnlyWhenRunningOutsideARepair() {
        // During re-pairing the old running state does not count as paired: no end, and the code-entry notification is quietly prepared as when not paired
        assertEquals(PairingNotice.EnterCode(null, quiet = true) to false, PairingNotice.follow(BuiltinShellStatus.Running, PairingDiscovery.Searching, repairing = true, submitted = false))
        assertEquals(PairingNotice.Done to true, PairingNotice.follow(BuiltinShellStatus.Running, PairingDiscovery.Idle, repairing = false, submitted = false))
    }

    /** The order of notifications in one pairing: first quietly prepared, once the window is found replaced by one that pops up, after the code is entered pairing in progress, once paired success and end; each adjacent two differ (resent only when changed). */
    @Test
    fun aPairingRunGoesQuietThenAlertThenWorkingThenDone() {
        val steps = listOf(
            BuiltinShellStatus.NotPaired to PairingDiscovery.Searching,
            BuiltinShellStatus.NotPaired to PairingDiscovery.Found(37001),
            BuiltinShellStatus.Connecting to PairingDiscovery.Found(37001),
            BuiltinShellStatus.Running to PairingDiscovery.Idle,
        ).map { (s, d) -> PairingNotice.follow(s, d, repairing = false, submitted = false) }
        assertEquals(
            listOf(
                PairingNotice.EnterCode(null, quiet = true) to false,
                PairingNotice.EnterCode(37001) to false,
                PairingNotice.Working to false,
                PairingNotice.Done to true,
            ),
            steps,
        )
        // After the window is found that one pops up and reminds again
        assertEquals(PairingNotice.REALERT_MS[0], PairingNotice.realertAfter(steps[1].first!!, 0))
    }

    @Test
    fun channelIsCreatedHighWhenMissing() {
        assertEquals(ChannelPlan.Create(PairingChannel.IDS.last()), PairingChannel.plan(emptyList()))
        assertEquals(PairingChannelHealth.Ready, PairingChannel.plan(emptyList()).health)
    }

    @Test
    fun channelKeepsWhatWorksMigratesOldOnesAndRespectsTheUser() {
        val old = PairingChannel.IDS.first()
        val new = PairingChannel.IDS.last()
        // One created by an old version, high enough: keep using it, no id change
        assertEquals(
            ChannelPlan.Use(old, PairingChannelHealth.Ready),
            PairingChannel.plan(listOf(ChannelSnapshot(old, NotificationManager.IMPORTANCE_HIGH, userSet = false))),
        )
        // One created by an old version, not high enough, and the user did not touch it: recreate under a new id
        assertEquals(
            ChannelPlan.Create(new),
            PairingChannel.plan(listOf(ChannelSnapshot(old, NotificationManager.IMPORTANCE_DEFAULT, userSet = false))),
        )
        // The user lowered it: not changed back, prompt instead
        assertEquals(
            ChannelPlan.Use(old, PairingChannelHealth.Lowered),
            PairingChannel.plan(listOf(ChannelSnapshot(old, NotificationManager.IMPORTANCE_DEFAULT, userSet = true))),
        )
        // The user turned it off: it cannot be sent
        assertEquals(
            ChannelPlan.Use(new, PairingChannelHealth.Off),
            PairingChannel.plan(listOf(ChannelSnapshot(new, NotificationManager.IMPORTANCE_NONE, userSet = true))),
        )
        // The newest id is not high enough either and there is no newer one to switch to: can only prompt
        assertEquals(
            ChannelPlan.Use(new, PairingChannelHealth.Lowered),
            PairingChannel.plan(listOf(ChannelSnapshot(new, NotificationManager.IMPORTANCE_LOW, userSet = false))),
        )
        // With both old and new present look at the new one
        assertEquals(
            ChannelPlan.Use(new, PairingChannelHealth.Ready),
            PairingChannel.plan(
                listOf(
                    ChannelSnapshot(old, NotificationManager.IMPORTANCE_LOW, userSet = true),
                    ChannelSnapshot(new, NotificationManager.IMPORTANCE_HIGH, userSet = false),
                ),
            ),
        )
    }

    @Test
    fun pausedFlagAndPausedStatusSuppressPairingNotices() {
        assertNull(PairingNotice.of(BuiltinShellStatus.Paused, PairingDiscovery.Found(37001)))
        assertEquals(
            null to true,
            PairingNotice.follow(BuiltinShellStatus.NotPaired, PairingDiscovery.Found(37001), repairing = false, submitted = false, paused = true),
        )
    }
}
