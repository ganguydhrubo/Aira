package com.ganguydhrubo.aira.core.cap.image

import com.ganguydhrubo.aira.core.tool.AgentTool

/** The image group: spend money once to generate/edit an image, and save an image in the workspace into the gallery. The saving tool is provided only when the user allows it. */
internal object ImageGroup {
    /** All declarations (not recognising this task's switches); used for knownTools and for the run record to recognise names. */
    val tools: List<AgentTool> = listOf(ImageGenerate, ImageEdit, ImageSave(ask = true))

    /** The tools actually given for this task: when saving is not turned on even the declaration is not sent. */
    fun forTask(saveEnabled: Boolean, askBeforeSave: Boolean): List<AgentTool> = buildList {
        add(ImageGenerate)
        add(ImageEdit)
        if (saveEnabled) add(ImageSave(askBeforeSave))
    }
}
