package com.ganguydhrubo.aira.task

import com.ganguydhrubo.aira.core.agent.FailKind
import com.ganguydhrubo.aira.core.agent.TaskState
import com.ganguydhrubo.aira.core.remote.RemoteSteer
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteTaskRecordTest {
    @Test fun terminalStatesRoundTrip() {
        val states = listOf(
            TaskState.Succeeded("answer"),
            TaskState.Succeeded("answer", verified = false, note = "unchecked", unconfirmed = listOf("a", "b"), reviewed = true),
            TaskState.Succeeded("answer", verified = false, reviewed = false),
            TaskState.Cancelled,
        ) + FailKind.entries.map { TaskState.Failed("why $it", it) }
        for (s in states) assertEquals(s, RemoteTaskRecord.decode(RemoteTaskRecord.encode(s)).state)
    }

    // The on-disk wording is its own, not tied to the enum names; if the stored format changes, change it here
    @Test fun storedFormatIsIndependentOfDomainNames() {
        assertEquals("""{"type":"failed","reason":"x","kind":"step_limit"}""",
            RemoteTaskRecord.encode(TaskState.Failed("x", FailKind.StepLimit)))
        assertEquals("""{"type":"failed","reason":"x","kind":"token_limit"}""",
            RemoteTaskRecord.encode(TaskState.Failed("x", FailKind.TokenLimit)))
        assertEquals("""{"type":"cancelled"}""", RemoteTaskRecord.encode(TaskState.Cancelled))
    }

    // The answer's evidence ledger does not go into the remote inbox
    @Test fun sourcesAreNotStored() {
        val s = TaskState.Succeeded("a", sources = listOf(com.ganguydhrubo.aira.core.safety.verify.AnswerSource(1, "screen", null, null, 1)))
        assertEquals(s.copy(sources = emptyList()), RemoteTaskRecord.decode(RemoteTaskRecord.encode(s)).state)
    }

    @Test fun legacyAndUnknownValuesDecodeSafely() {
        // What it looked like when the domain type was serialized directly before merging: the kind is the enum name
        assertEquals(TaskState.Failed("stopped", FailKind.Interrupted),
            RemoteTaskRecord.decode("""{"type":"failed","reason":"stopped","kind":"Interrupted"}""").state)
        assertEquals(TaskState.Succeeded("a", verified = false, note = "n", unconfirmed = listOf("x")),
            RemoteTaskRecord.decode("""{"type":"done","answer":"a","verified":false,"note":"n","sources":[],"unconfirmed":["x"]}""").state)
        // Kinds and extra fields written by a newer version
        assertEquals(TaskState.Failed("r", FailKind.Environment),
            RemoteTaskRecord.decode("""{"type":"failed","reason":"r","kind":"something_new","extra":1}""").state)
        for (bad in listOf("", "not json", "[]", "{}", """{"type":"paused"}""", """{"type":"done"}""", """{"type":"done","answer":3}"""))
            assertEquals(bad, RemoteTaskRecord.UNREADABLE, RemoteTaskRecord.decode(bad).state)
    }

    @Test fun steersRoundTripAndSkipBrokenEntries() {
        val steers = listOf(RemoteSteer("m1", "joined"), RemoteSteer("m2", "not_applied"))
        assertEquals(steers, RemoteTaskRecord.decodeSteers(RemoteTaskRecord.encodeSteers(steers)))
        assertEquals(listOf(RemoteSteer("m1", "joined")),
            RemoteTaskRecord.decodeSteers("""[{"messageId":"m1","state":"joined","x":1},{"messageId":"m2"},3]"""))
        assertEquals(emptyList<RemoteSteer>(), RemoteTaskRecord.decodeSteers("{"))
    }
}
