package plus.maa.backend.repository.entity

import plus.maa.backend.service.model.UserRole
import java.time.Instant

/** 新用户的 userId 为 0 时由数据库生成并回填。 */
data class UserEntity(
    var userId: Long = 0,
    var userName: String = "",
    var email: String = "",
    var password: String = "",
    var activated: Boolean = false,
    var pwdUpdateTime: Instant = Instant.MIN,
    var followingCount: Int = 0,
    var fansCount: Int = 0,
    var role: UserRole = UserRole.USER,
    var banId: Long? = null,
)
