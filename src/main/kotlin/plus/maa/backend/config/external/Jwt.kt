package plus.maa.backend.config.external

data class Jwt(
    var header: String = "Authorization",
    /** 访问令牌有效期（秒）。 */
    var expire: Long = 21600,
    /** 刷新令牌有效期（秒）。 */
    var refreshExpire: Long = (30 * 24 * 60 * 60).toLong(),
    var secret: String = "",
)
