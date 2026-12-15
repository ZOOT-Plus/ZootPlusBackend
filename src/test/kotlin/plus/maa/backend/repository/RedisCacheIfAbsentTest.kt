package plus.maa.backend.repository

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** setCacheIfAbsent 是内联函数，需要模拟底层 Redis 操作。 */
@OptIn(RedisCache.RedisCacheInternalApi::class)
class RedisCacheIfAbsentTest {
    private val values = mockk<ValueOperations<String, String>>()
    private val redisTemplate = mockk<StringRedisTemplate>()
    private val redisCache = RedisCache(60, redisTemplate)

    init {
        every { redisTemplate.opsForValue() } returns values
    }

    @Test
    fun `absent key with ttl returns true and writes`() {
        every { values.setIfAbsent(any<String>(), any<String>(), any<Duration>()) } returns true

        val result = redisCache.setCacheIfAbsent("HasBeenSentVCode:a@b.c", 60, 60.seconds)

        assertTrue(result, "key 不存在时应视为本次写入成功")
        verify(exactly = 1) { values.setIfAbsent(any<String>(), any<String>(), any<Duration>()) }
    }

    @Test
    fun `existing key with ttl returns false and does not overwrite`() {
        every { values.setIfAbsent(any<String>(), any<String>(), any<Duration>()) } returns false

        val result = redisCache.setCacheIfAbsent("HasBeenSentVCode:a@b.c", 60, 60.seconds)

        assertFalse(result, "key 已存在时应视为未写入")
    }

    @Test
    fun `absent key without ttl returns true`() {
        every { values.setIfAbsent(any<String>(), any<String>()) } returns true

        val result = redisCache.setCacheIfAbsent("k", "v", 0.seconds)

        assertTrue(result)
        verify(exactly = 0) { values.setIfAbsent(any<String>(), any<String>(), any<Duration>()) }
    }

    @Test
    fun `existing key without ttl returns false`() {
        every { values.setIfAbsent(any<String>(), any<String>()) } returns false

        val result = redisCache.setCacheIfAbsent("k", "v", 0.seconds)

        assertFalse(result)
    }
}
