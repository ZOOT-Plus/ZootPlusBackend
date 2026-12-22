package plus.maa.backend.config.external

data class Cache(
    /** Redis 默认过期时间（秒），非正数表示不过期。 */
    var defaultExpire: Long = 60,
)
