package com.ganguydhrubo.aira.cap.sandbox

import com.ganguydhrubo.aira.core.workspace.NioFdSys
import com.ganguydhrubo.aira.core.workspace.WorkspaceFileGate

/** The gate in JVM tests (an approximation by path; on the phone it is AndroidFdSys.gate). */
internal val JVM_GATE = WorkspaceFileGate(NioFdSys)
