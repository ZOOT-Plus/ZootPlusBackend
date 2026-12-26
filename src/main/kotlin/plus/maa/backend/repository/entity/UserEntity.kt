package plus.maa.backend.repository.entity

import java.time.Instant

/** 新用户的 userId 为 0 时由数据库生成并回填。 */
data class UserEntity(
    var userId: Long = 0,
    var userName: String = "",
    var email: String = "",
    var password: String = "",
    var status: Int = 0,
    var pwdUpdateTime: Instant = Instant.MIN,
    var followingCount: Int = 0,
    var fansCount: Int = 0,
)
