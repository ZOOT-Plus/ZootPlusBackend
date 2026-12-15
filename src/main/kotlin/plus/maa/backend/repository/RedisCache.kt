package plus.maa.backend.repository

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.SerializationException
import org.apache.commons.lang3.Strings
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.io.ClassPathResource
import org.springframework.dao.InvalidDataAccessApiUsageException
import org.springframework.data.redis.RedisSystemException
import org.springframework.data.redis.core.ScanOptions
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.stereotype.Component
import plus.maa.backend.common.serialization.defaultJson
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

@RedisCache.RedisCacheInternalApi
val log = KotlinLogging.logger { }

@Component
@OptIn(RedisCache.RedisCacheInternalApi::class)
class RedisCache(
    @Value($$"${maa-copilot.cache.default-expire}") expire: Int,
    @RedisCacheInternalApi
    val redisTemplate: StringRedisTemplate,
) {
    @Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
    @RequiresOptIn("only public for technical reason, do not use this directly", RequiresOptIn.Level.ERROR)
    annotation class RedisCacheInternalApi

    @RedisCacheInternalApi
    final val expire = expire.seconds

    private val supportUnlink = AtomicBoolean(true)

    @RedisCacheInternalApi
    val incZSetRedisScript: RedisScript<Any> = RedisScript.of(ClassPathResource("redis-lua/incZSet.lua"))

    @RedisCacheInternalApi
    val removeKVIfEqualsScript: RedisScript<Boolean> = RedisScript.of(
        ClassPathResource("redis-lua/removeKVIfEquals.lua"),
        Boolean::class.java,
    )

    final inline fun <reified T : Any> setData(key: String, value: T) {
        setCache(key, value, 0.seconds)
    }

    final inline fun <reified T> setCache(key: String, value: T, timeout: Duration = expire) {
        val encoded = getJson(value) ?: return
        setCacheString(key, encoded, timeout)
    }

    @RedisCacheInternalApi
    fun setCacheString(key: String, encoded: String, timeout: Duration = expire) {
        if (!timeout.isPositive()) {
            redisTemplate.opsForValue()[key] = encoded
        } else {
            redisTemplate.opsForValue().set(key, encoded, timeout.toJavaDuration())
        }
    }

    /** 仅当本次成功写入时返回 true。 */
    final inline fun <reified T> setCacheIfAbsent(key: String, value: T, timeout: Duration): Boolean {
        val encoded = getJson(value) ?: return false
        return setCacheStringIfAbsent(key, encoded, timeout)
    }

    @RedisCacheInternalApi
    fun setCacheStringIfAbsent(key: String, jsonString: String, timeout: Duration): Boolean {
        val result = if (!timeout.isPositive()) {
            redisTemplate.opsForValue().setIfAbsent(key, jsonString) == true
        } else {
            redisTemplate.opsForValue().setIfAbsent(key, jsonString, timeout.toJavaDuration()) == true
        }
        return result
    }

    final inline fun <reified T> addSet(key: String, set: Collection<T>, timeout: Duration) {
        if (set.isEmpty()) {
            return
        }
        val jsonList = arrayOfNulls<String>(set.size)
        for ((i, t) in set.withIndex()) {
            val json = getJson(t) ?: return
            jsonList[i] = json
        }
        return addSetJsonStrings(key, jsonList, timeout)
    }

    @RedisCacheInternalApi
    fun addSetJsonStrings(key: String, jsonList: Array<String?>, timeout: Duration) {
        if (!timeout.isPositive()) {
            redisTemplate.opsForSet().add(key, *jsonList)
        } else {
            redisTemplate.opsForSet().add(key, *jsonList)
            redisTemplate.expire(key, timeout.toJavaDuration())
        }
    }

    /** 为避免频繁裁剪，成员数超过 size + 50 时才保留分数最高的 size 项。timeout 单位为秒。 */
    fun incZSet(key: String, member: String, incScore: Double, size: Long, timeout: Long) {
        redisTemplate.execute(
            incZSetRedisScript,
            listOf(key),
            member,
            incScore.toString(),
            size.toString(),
            timeout.toString(),
        )
    }

    fun getZSet(key: String, start: Long, end: Long): Set<String>? {
        return redisTemplate.opsForZSet().range(key, start, end)
    }

    fun getZSetReverse(key: String, start: Long, end: Long): Set<String>? {
        return redisTemplate.opsForZSet().reverseRange(key, start, end)
    }

    final inline fun <reified T> valueMemberInSet(key: String, value: T): Boolean {
        val json = getJson(value) ?: return false
        return jsonStringMemberInSet(key, json)
    }

    @RedisCacheInternalApi
    fun jsonStringMemberInSet(key: String, jsonString: String): Boolean {
        return try {
            redisTemplate.opsForSet().isMember(key, jsonString) == true
        } catch (e: Exception) {
            log.error(e) { e.message }
            false
        }
    }

    final inline fun <reified T> getCache(key: String, noinline onMiss: (() -> T)? = null, timeout: Duration = expire): T? {
        try {
            var cached = redisTemplate.opsForValue()[key]
            if (cached.isNullOrEmpty()) {
                if (onMiss == null) {
                    return null
                }
                synchronized(RedisCache::class.java) {
                    cached = redisTemplate.opsForValue()[key]
                    if (cached.isNullOrEmpty()) {
                        val result = onMiss()
                        setCache(key, result, timeout)
                        return result
                    }
                }
            }
            return cached?.let { defaultJson.decodeFromString<T>(it) }
        } catch (e: Exception) {
            log.error(e) { e.message }
            return null
        }
    }

    final inline fun <reified T> updateCache(key: String, defaultValue: T, onUpdate: (T) -> T, timeout: Duration = expire) {
        var result: T
        try {
            synchronized(RedisCache::class.java) {
                val cached = redisTemplate.opsForValue()[key]
                result = if (cached.isNullOrEmpty()) {
                    defaultValue
                } else {
                    defaultJson.decodeFromString(cached)
                }
                result = onUpdate(result)
                setCache(key, result, timeout)
            }
        } catch (e: Exception) {
            log.error(e) { e.message }
        }
    }

    @JvmOverloads
    fun removeCache(key: String, notUseUnlink: Boolean = false) {
        removeCache(listOf(key), notUseUnlink)
    }

    @JvmOverloads
    fun removeCache(keys: Collection<String>, notUseUnlink: Boolean = false) {
        if (!notUseUnlink && supportUnlink.get()) {
            val exceptionHandler = { e: Exception ->
                val cause = e.cause
                if (cause == null || !Strings.CS.containsAny(
                        cause.message,
                        "unknown command",
                        "not support",
                    )
                ) {
                    throw e
                }
                if (supportUnlink.compareAndSet(true, false)) {
                    log.warn { "当前连接的 Redis Service 可能不支持 Unlink 命令，切换为 Del" }
                }
            }
            try {
                redisTemplate.unlink(keys)
                return
            } catch (e: InvalidDataAccessApiUsageException) {
                exceptionHandler(e)
            } catch (e: RedisSystemException) {
                exceptionHandler(e)
            }
        }

        redisTemplate.delete(keys)
    }

    final inline fun <reified T> removeKVIfEquals(key: String, value: T): Boolean {
        val json = getJson(value) ?: return false
        return redisTemplate.execute(removeKVIfEqualsScript, listOf(key), json) == true
    }

    // SCAN 会阻塞调用线程；并发写入的键可能不在扫描结果中。
    fun removeCacheByPattern(pattern: String) {
        val batchSize = 2000
        val scanOptions = ScanOptions.scanOptions()
            .count(batchSize.toLong())
            .match(pattern)
            .build()

        val keysToDelete: MutableList<String> = ArrayList(batchSize)

        redisTemplate.scan(scanOptions).use { cursor ->
            while (cursor.hasNext()) {
                val key = cursor.next()
                keysToDelete.add(key)

                if (keysToDelete.size >= batchSize) {
                    removeCache(keysToDelete)
                    keysToDelete.clear()
                }
            }
        }
        if (keysToDelete.isNotEmpty()) {
            removeCache(keysToDelete)
        }
    }

    @RedisCacheInternalApi
    final inline fun <reified T> getJson(value: T): String? = try {
        defaultJson.encodeToString(value)
    } catch (e: SerializationException) {
        log.debug { e.message }
        null
    } catch (e: IllegalArgumentException) {
        log.debug { e.message }
        null
    }
}
