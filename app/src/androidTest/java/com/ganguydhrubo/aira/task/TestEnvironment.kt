package com.ganguydhrubo.aira.task

import androidx.test.platform.app.InstrumentationRegistry

/** For device tests: the one task environment inside the app under test (swap the model source, evaluation hooks, look at the screen picture). */
internal val testTasks: TaskEnvironment
    get() = TaskEnvironment.of(InstrumentationRegistry.getInstrumentation().targetContext)
