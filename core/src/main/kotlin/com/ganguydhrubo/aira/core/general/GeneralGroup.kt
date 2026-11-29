package com.ganguydhrubo.aira.core.general

import com.ganguydhrubo.aira.core.tool.AgentTool

/** General tools (not tied to any one screen): wait, look back, ask the user, confirm, hand over to the user, handle obstacles, finish when it cannot be done, read knowledge and skills, write a skill at the user's request, memory, and look up the record of earlier turns of this conversation. In the order sent to the model. */
internal object GeneralGroup {
    val tools: List<AgentTool> = listOf(
        Wait, ViewPastScreens, ViewUserScreen, AskUser, RequestConfirmation, HandToUser, HandleObstacle, EndNotDone,
        KnowledgeSearch, KnowledgeRead, SkillSearch, SkillRead, SkillSave, MemorySearch, MemorySave, MemoryEdit, ProfileEdit, HistoryRead, NoticesRead, WebSearchTool, ScheduleTask, SpawnAgent,
        TaskMemorySearch, TaskMemoryTimeline, TaskMemoryStepRead,
        com.ganguydhrubo.aira.core.self.SettingsList, com.ganguydhrubo.aira.core.self.SettingsSet,
    ) + com.ganguydhrubo.aira.core.self.SelfGroup.tools
}
