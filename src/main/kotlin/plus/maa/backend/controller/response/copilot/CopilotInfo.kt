package plus.maa.backend.controller.response.copilot

import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType
import java.time.LocalDateTime

@Serializable
data class CopilotInfo(
    val id: Long,
    val type: CopilotType,
    // 仅 VIDEO 作业提供视频链接。
    val videoUrl: String? = null,
    @Contextual
    val uploadTime: LocalDateTime,
    val uploaderId: String,
    val uploader: String,
    val views: Long = 0,
    val hotScore: Double = 0.0,
    var available: Boolean = false,
    @field:Schema(requiredMode = REQUIRED)
    var ratingLevel: Int = 0,
    var notEnoughRating: Boolean = false,
    @field:Schema(requiredMode = REQUIRED)
    var ratingRatio: Double = 0.0,
    var ratingType: Int = 0,
    val commentsCount: Long = 0,
    val content: String,
    @field:Schema(requiredMode = REQUIRED)
    val like: Long = 0,
    @field:Schema(requiredMode = REQUIRED)
    val dislike: Long = 0,
    val commentStatus: CommentStatus = CommentStatus.ENABLED,
    @field:Schema(requiredMode = REQUIRED)
    val status: CopilotSetStatus = CopilotSetStatus.PUBLIC,
)
