package plus.maa.backend.repository.entity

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
)

fun CopilotSetEntity.setCopilotIdsWithCheck(ids: Collection<Long>) {
    val distinctIds = ids.distinct()
    check(distinctIds.size <= 1000) { "作业集总作业数量不能超过1000条" }
    copilotIds = distinctIds
}
