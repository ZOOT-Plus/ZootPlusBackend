package plus.maa.backend.controller.response.user

import io.swagger.v3.oas.annotations.media.Schema
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.model.UserRole
import java.time.Instant

@Schema(description = "用户可对外公开的信息")
@Serializable
data class MaaUserInfo(
    val id: String,
    val userName: String,
    val activated: Boolean = false,
    val followingCount: Int = 0,
    val fansCount: Int = 0,
    val relation: RelationType? = null,
    val specialFollow: Boolean = false,
    @Contextual val followedAt: Instant? = null,
    val role: UserRole = UserRole.USER,
    val banned: Boolean = false,
) {
    constructor(user: UserEntity) : this(
        id = user.userId.toString(),
        userName = user.userName,
        activated = user.activated,
        role = user.role,
        banned = user.banId != null,
        followingCount = user.followingCount,
        fansCount = user.fansCount,
    )
}
