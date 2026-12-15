package plus.maa.backend.repository

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.Cursor
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class RedisCacheTest {
    private val template = mockk<StringRedisTemplate>()
    private val cache = RedisCache(60, template)

    @Test
    fun `setIfAbsent forwards the expiry and reports whether the key was created`() {
        val values = mockk<ValueOperations<String, String>>()
        every { template.opsForValue() } returns values
        every { values.setIfAbsent("ttl", "42", Duration.ofSeconds(30)) } returnsMany listOf(true, false)
        every { values.setIfAbsent("persistent", "42") } returnsMany listOf(true, false)

        assertTrue(cache.setCacheIfAbsent("ttl", 42, 30.seconds))
        assertFalse(cache.setCacheIfAbsent("ttl", 42, 30.seconds))
        assertTrue(cache.setCacheIfAbsent("persistent", 42, 0.seconds))
        assertFalse(cache.setCacheIfAbsent("persistent", 42, 0.seconds))
    }

    @Test
    fun `pattern invalidation unlinks matches on the caller thread before returning`() {
        val cursor = mockk<Cursor<String>>(relaxUnitFun = true)
        every { template.scan(any()) } returns cursor
        every { cursor.hasNext() } returnsMany listOf(true, false)
        every { cursor.next() } returns "home:hot:1"
        val caller = Thread.currentThread()
        every { template.unlink(listOf("home:hot:1")) } answers {
            assertSame(caller, Thread.currentThread())
            1L
        }

        cache.removeCacheByPattern("home:hot:*")

        verify { template.unlink(listOf("home:hot:1")) }
        verify { cursor.close() }
    }
}
