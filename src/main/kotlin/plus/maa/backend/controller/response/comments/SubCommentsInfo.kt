package plus.maa.backend.controller.response.comments

import io.swagger.v3.oas.annotations.media.Schema
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import java.time.LocalDateTime

@Serializable
data class SubCommentsInfo(
    val commentId: Long,
    val uploader: String,
    val uploaderId: String,
    val message: String,
    @Contextual
    val uploadTime: LocalDateTime,
    val like: Long = 0,
    val dislike: Long = 0,
    @field:Schema(description = "当前用户的评分：0 未评价，1 赞，2 踩。")
    val ratingType: Int,
    val fromCommentId: Long,
    val mainCommentId: Long,
    val deleted: Boolean = false,
)
