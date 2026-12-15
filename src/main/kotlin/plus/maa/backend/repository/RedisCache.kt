package plus.maa.backend.repository

import io.github.oshai.kotlinlogging.KotlinLogging
import io.valkey.commands.JedisCommands
import io.valkey.exceptions.JedisDataException
import io.valkey.params.ScanParams
import io.valkey.params.SetParams
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import plus.maa.backend.common.serialization.defaultJson
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Component
class RedisCache(
    @Value($$"${maa-copilot.cache.default-expire}") expire: Int,
    private val redis: JedisCommands,
) {
    @PublishedApi
    internal val expire = expire.seconds

    @PublishedApi
    internal val log = KotlinLogging.logger { }

    private val supportUnlink = AtomicBoolean(true)
    private val incZSetScript = checkNotNull(javaClass.getResource("/redis-lua/incZSet.lua")).readText()
    private val removeKVIfEqualsScript = checkNotNull(javaClass.getResource("/redis-lua/removeKVIfEquals.lua")).readText()

    final inline fun <reified T : Any> setData(key: String, value: T) {
        setCache(key, value, Duration.ZERO)
    }

    final inline fun <reified T> setCache(key: String, value: T, timeout: Duration = expire) {
        setCacheString(key, getJson(value) ?: return, timeout, false)
    }

    /** 仅当本次成功写入时返回 true。 */
    final inline fun <reified T> setCacheIfAbsent(key: String, value: T, timeout: Duration): Boolean {
        return setCacheString(key, getJson(value) ?: return false, timeout, true)
    }

    @PublishedApi
    internal fun setCacheString(key: String, value: String, timeout: Duration, onlyIfAbsent: Boolean): Boolean {
        val params = SetParams()
        if (timeout.isPositive()) params.px(timeout.inWholeMilliseconds)
        if (onlyIfAbsent) params.nx()
        return redis.set(key, value, params) == "OK"
    }

    fun addSet(key: String, ids: Collection<Long>, timeout: Duration) {
        if (ids.isEmpty()) return
        redis.sadd(key, *ids.map(Long::toString).toTypedArray())
        if (timeout.isPositive()) redis.pexpire(key, timeout.inWholeMilliseconds)
    }

    /** 为避免频繁裁剪，成员数超过 size + 50 时才保留分数最高的 size 项。timeout 单位为秒。 */
    fun incZSet(key: String, member: String, incScore: Double, size: Long, timeout: Long) {
        redis.eval(incZSetScript, 1, key, member, incScore.toString(), size.toString(), timeout.toString())
    }

    fun getZSetReverse(key: String, start: Long, end: Long): List<String> = redis.zrevrange(key, start, end)

    fun valueMemberInSet(key: String, id: Long): Boolean = try {
        redis.sismember(key, id.toString())
    } catch (e: Exception) {
        log.error(e) { e.message }
        false
    }

    final inline fun <reified T> getCache(key: String): T? = try {
        getCacheString(key)?.let { defaultJson.decodeFromString<T>(it) }
    } catch (e: Exception) {
        log.error(e) { e.message }
        null
    }

    @PublishedApi
    internal fun getCacheString(key: String): String? = redis.get(key)

    fun removeCache(vararg keys: String) {
        if (keys.isEmpty()) return
        if (supportUnlink.get()) {
            try {
                redis.unlink(*keys)
                return
            } catch (e: JedisDataException) {
                val message = e.message.orEmpty()
                if ("unknown command" !in message && "not support" !in message) throw e
                if (supportUnlink.compareAndSet(true, false)) {
                    log.warn { "当前 Redis 不支持 UNLINK，切换为 DEL" }
                }
            }
        }
        redis.del(*keys)
    }

    fun removeKVIfEquals(key: String, value: String): Boolean =
        redis.eval(removeKVIfEqualsScript, 1, key, defaultJson.encodeToString(value)) == 1L

    // SCAN 可能返回空页，只有游标归零才表示扫描结束。
    fun removeCacheByPattern(pattern: String) {
        val batchSize = 2000
        val params = ScanParams().count(batchSize).match(pattern)
        var cursor = ScanParams.SCAN_POINTER_START
        do {
            val page = redis.scan(cursor, params)
            for (batch in page.result.chunked(batchSize)) {
                removeCache(*batch.toTypedArray())
            }
            cursor = page.cursor
        } while (cursor != ScanParams.SCAN_POINTER_START)
    }

    @PublishedApi
    internal final inline fun <reified T> getJson(value: T): String? = try {
        defaultJson.encodeToString(value)
    } catch (e: IllegalArgumentException) {
        log.debug { e.message }
        null
    }
}
