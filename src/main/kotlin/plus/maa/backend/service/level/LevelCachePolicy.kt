package plus.maa.backend.service.level

object LevelCachePolicy {
    private val VERSION_PATTERN = Regex("^[0-9a-f]{32}$")

    const val IMMUTABLE = "public, max-age=31536000, immutable"

    const val SHORT = "public, max-age=60"

    /** WAF 按原始查询串区分缓存键。只长期缓存参数顺序和布尔写法固定的 URL，避免同一内容占用多份缓存。 */
    fun canonicalQuery(v: String, lite: Boolean, withSize: Boolean): String = buildString {
        append("v=").append(v)
        if (lite) append("&lite=true")
        if (withSize) append("&withSize=true")
    }

    fun isImmutableHit(v: String?, currentVersion: String, rawQueryString: String?, lite: Boolean, withSize: Boolean): Boolean =
        v != null && VERSION_PATTERN.matches(v) && v == currentVersion &&
            rawQueryString == canonicalQuery(v, lite, withSize)

    fun cacheControl(v: String?, currentVersion: String, rawQueryString: String?, lite: Boolean, withSize: Boolean): String =
        if (isImmutableHit(v, currentVersion, rawQueryString, lite, withSize)) IMMUTABLE else SHORT
}
