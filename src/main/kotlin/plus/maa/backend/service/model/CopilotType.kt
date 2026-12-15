package plus.maa.backend.service.model

import kotlinx.serialization.Serializable

@Serializable
enum class CopilotType {
    /** 自动化脚本作业（MAA copilot 格式） */
    PRTS,
    VIDEO,
}
