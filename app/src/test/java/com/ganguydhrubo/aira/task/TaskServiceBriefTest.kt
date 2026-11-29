package com.ganguydhrubo.aira.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The extra note attached when the foreground hands out work goes to the service with the start-task request; if none is attached, this item is not carried. */
class TaskServiceBriefTest {
    @Test fun startCarriesBrief() {
        val extras = TaskService.startExtras("Book tomorrow morning's ticket", conversationId = "c1", messageId = null, brief = "x").toMap()
        assertEquals("x", extras[TaskService.EXTRA_BRIEF])
        assertEquals("Book tomorrow morning's ticket", extras[TaskService.EXTRA_GOAL])
        assertEquals("c1", extras[TaskService.EXTRA_CONVERSATION])
        assertFalse(TaskService.EXTRA_MESSAGE_ID in extras)
        val plain = TaskService.startExtras("Book a ticket", conversationId = null, messageId = null, brief = null).toMap()
        assertFalse(TaskService.EXTRA_BRIEF in plain)
        assertFalse(TaskService.EXTRA_CONVERSATION in plain)
    }
}
