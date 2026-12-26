package plus.maa.backend.controller.request.copilot

import jakarta.validation.constraints.Max
import kotlinx.serialization.Serializable
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType

@Serializable
data class CopilotQueriesRequest(
    val page: Int = 0,
    @field:Max(value = 100, message = "单页大小不得超过{value}")
    val limit: Int = 10,
    val levelKeyword: String? = null,
    val operator: String? = null,
    val content: String? = null,
    val document: String? = null,
    val uploaderId: String? = null,
    val desc: Boolean = true,
    val orderBy: String? = null,
    val language: String? = null,
    val copilotIds: List<Long>? = null,
    val status: CopilotSetStatus? = null,
    val type: CopilotType? = null,
    val onlyFollowing: Boolean = false,
)
