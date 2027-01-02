package plus.maa.backend.repository.entity

import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.service.model.CopilotSetStatus
import java.time.LocalDateTime

data class CopilotSetEntity(
    var id: Long = 0,
    var name: String = "",
    var description: String = "",
    var copilotIds: List<Long> = emptyList(),
    var views: Long = 0,
    var hotScore: Double = 0.0,
    var creatorId: Long = 0,
    var createTime: LocalDateTime,
    var updateTime: LocalDateTime,
    var status: CopilotSetStatus = CopilotSetStatus.PUBLIC,
    var delete: Boolean = false,
    var banId: Long? = null,
)

fun CopilotSetEntity.setCopilotIdsWithCheck(ids: Collection<Long>) {
    val distinctIds = ids.distinct()
    if (distinctIds.size > 1000) throw MaaResultException(MaaStatusCode.COPILOT_SET_LIMIT)
    copilotIds = distinctIds
}
