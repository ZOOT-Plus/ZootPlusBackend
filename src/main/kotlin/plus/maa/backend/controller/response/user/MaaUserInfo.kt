package plus.maa.backend.controller.response.user

import io.swagger.v3.oas.annotations.media.Schema
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import plus.maa.backend.repository.entity.MaaUser
import plus.maa.backend.repository.entity.UserEntity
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
) {
    constructor(user: MaaUser) : this(
        id = user.userId!!,
        userName = user.userName,
        activated = user.status == 1,
        followingCount = user.followingCount,
        fansCount = user.fansCount,
    )
    constructor(user: UserEntity) : this(
        id = user.userId.toString(),
        userName = user.userName,
        activated = user.status == 1,
        followingCount = user.followingCount,
        fansCount = user.fansCount,
    )
}
