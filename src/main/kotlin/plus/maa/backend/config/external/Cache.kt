package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class Cache(
    /** Redis 默认过期时间（秒），非正数表示不过期。 */
    val defaultExpire: Long = 60,
)
