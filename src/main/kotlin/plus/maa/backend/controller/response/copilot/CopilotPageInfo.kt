package plus.maa.backend.controller.response.copilot

import kotlinx.serialization.Serializable

@Serializable
data class CopilotPageInfo(
    val hasNext: Boolean,
    val page: Int,
    val total: Long,
    val data: List<CopilotInfo>,
)
