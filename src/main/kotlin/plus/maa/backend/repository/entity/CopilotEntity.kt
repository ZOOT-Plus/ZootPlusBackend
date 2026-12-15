package plus.maa.backend.repository.entity

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType
import java.time.LocalDateTime

@Serializable
data class CopilotEntity(
    // 0 表示尚未分配自增 ID。
    var copilotId: Long = 0,

    var type: CopilotType = CopilotType.PRTS,

    var stageName: String = "",

    var uploaderId: Long = 0,

    var views: Long = 0L,

    var ratingLevel: Int = 0,

    // 好评率保留一位小数，ratingLevel 为其十倍。
    var ratingRatio: Double = 0.0,

    var likeCount: Long = 0L,

    var dislikeCount: Long = 0L,

    var hotScore: Double = 0.0,

    var title: String = "",

    var details: String? = null,

    @Contextual
    var firstUploadTime: LocalDateTime = LocalDateTime.now(),

    @Contextual
    var uploadTime: LocalDateTime = LocalDateTime.now(),

    var content: String = "",

    var status: CopilotSetStatus = CopilotSetStatus.PUBLIC,

    var commentStatus: CommentStatus = CommentStatus.ENABLED,

    var delete: Boolean = false,

    @Contextual
    var deleteTime: LocalDateTime? = null,

    var notification: Boolean = false,
)
