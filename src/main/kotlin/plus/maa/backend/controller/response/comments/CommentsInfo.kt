package plus.maa.backend.controller.response.comments

import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import java.time.LocalDateTime

@Serializable
data class CommentsInfo(
    val commentId: Long,
    val uploader: String,
    val uploaderId: String,
    val message: String,
    @Contextual
    val uploadTime: LocalDateTime,
    val like: Long = 0,
    val dislike: Long = 0,
    val topping: Boolean = false,
    val subCommentsInfos: List<SubCommentsInfo>,
)
