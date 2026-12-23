package plus.maa.backend.config.external

import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Serializable
data class Jwt(
    var header: String = "Authorization",
    /** 访问令牌有效期（秒）。 */
    var expire: Long = 21600,
    /** 刷新令牌有效期（秒）。 */
    var refreshExpire: Long = (30 * 24 * 60 * 60).toLong(),
    var secret: String = "",
    /** 所有实例支持双读后，统一切换为签发秒级令牌；未设置时继续签发毫秒令牌。 */
    var standardTokensFrom: Instant? = null,
)
