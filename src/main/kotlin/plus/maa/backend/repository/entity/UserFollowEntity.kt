package plus.maa.backend.repository.entity

import java.time.LocalDateTime

data class UserFollowEntity(
    var userId: Long = 0,
    var followUserId: Long = 0,
    var specialFollow: Boolean = false,
    var updatedAt: LocalDateTime = LocalDateTime.now(),
)
