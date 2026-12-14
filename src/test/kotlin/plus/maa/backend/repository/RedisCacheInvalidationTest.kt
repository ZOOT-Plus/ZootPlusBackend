package plus.maa.backend.repository

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.Cursor
import org.springframework.data.redis.core.StringRedisTemplate
import kotlin.test.assertSame

class RedisCacheInvalidationTest {
    @Test
    fun `pattern invalidation unlinks matches on the caller thread before returning`() {
        val template = mockk<StringRedisTemplate>()
        val cursor = mockk<Cursor<String>>(relaxUnitFun = true)
        every { template.scan(any()) } returns cursor
        every { cursor.hasNext() } returnsMany listOf(true, false)
        every { cursor.next() } returns "home:hot:1"
        val caller = Thread.currentThread()
        every { template.unlink(listOf("home:hot:1")) } answers {
            assertSame(caller, Thread.currentThread())
            1L
        }

        RedisCache(60, template).removeCacheByPattern("home:hot:*")

        verify { template.unlink(listOf("home:hot:1")) }
        verify { cursor.close() }
    }
}
