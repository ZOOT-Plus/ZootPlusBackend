package plus.maa.backend.repository.entity

import java.time.LocalDateTime

class CommentsArea(
    var id: String? = null,
    val copilotId: Long,
    // 直接回复的评论，可能不是主评论。
    val fromCommentId: String? = null,
    val uploaderId: String,
    var message: String,
    var likeCount: Long = 0,
    var dislikeCount: Long = 0,
    val uploadTime: LocalDateTime = LocalDateTime.now(),
    var topping: Boolean = false,
    var delete: Boolean = false,
    var deleteTime: LocalDateTime? = null,
    // 所属主评论的 ID，主评论自身为 null。
    val mainCommentId: String? = null,
    // 是否接收回复邮件。
    var notification: Boolean = false,
)
