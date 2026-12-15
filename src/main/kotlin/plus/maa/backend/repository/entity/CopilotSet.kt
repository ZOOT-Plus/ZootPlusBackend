package plus.maa.backend.repository.entity

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import plus.maa.backend.common.model.CopilotSetType
import plus.maa.backend.service.model.CopilotSetStatus
import java.time.LocalDateTime

@Serializable
data class CopilotSet(
    val id: Long = 0,
    var name: String,
    var description: String,
    /** 按添加顺序保留唯一的作业 ID。 */
    override var copilotIds: MutableList<Long>,
    val creatorId: String,
    @Contextual
    val createTime: LocalDateTime,
    @Contextual
    var updateTime: LocalDateTime,
    var status: CopilotSetStatus,
    @Transient var delete: Boolean = false,
    @Transient var deleteTime: LocalDateTime? = null,
) : CopilotSetType
