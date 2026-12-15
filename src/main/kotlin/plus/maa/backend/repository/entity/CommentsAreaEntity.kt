package plus.maa.backend.repository.entity

import java.time.LocalDateTime

data class CommentsAreaEntity(
    var id: Long = 0,
    var copilotId: Long = 0,
    var fromCommentId: Long? = null,
    var uploaderId: Long = 0,
    var message: String = "",
    var likeCount: Long = 0,
    var dislikeCount: Long = 0,
    var uploadTime: LocalDateTime = LocalDateTime.now(),
    var topping: Boolean = false,
    var delete: Boolean = false,
    var deleteTime: LocalDateTime? = null,
    var mainCommentId: Long? = null,
    var notification: Boolean = false,
)
