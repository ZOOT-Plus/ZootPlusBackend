package plus.maa.backend.repository

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.valkey.commands.JedisCommands
import io.valkey.params.ScanParams
import io.valkey.params.SetParams
import io.valkey.resps.ScanResult
import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class RedisCacheTest {
    private val redis = mockk<JedisCommands>()
    private val cache = RedisCache(60, redis)

    @Test
    fun `setIfAbsent forwards the expiry and reports whether the key was created`() {
        every { redis.set("ttl", "42", SetParams().nx().px(30_000)) } returnsMany listOf("OK", null)
        every { redis.set("persistent", "42", SetParams().nx()) } returnsMany listOf("OK", null)

        assertTrue(cache.setCacheIfAbsent("ttl", 42, 30.seconds))
        assertFalse(cache.setCacheIfAbsent("ttl", 42, 30.seconds))
        assertTrue(cache.setCacheIfAbsent("persistent", 42, 0.seconds))
        assertFalse(cache.setCacheIfAbsent("persistent", 42, 0.seconds))
    }

    @Test
    fun `verification compares the stored JSON string and accepts only Lua success`() {
        every { redis.eval(any(), 1, "vcode", "\"ABC123\"") } returnsMany listOf(1L, null)

        assertTrue(cache.removeKVIfEquals("vcode", "ABC123"))
        assertFalse(cache.removeKVIfEquals("vcode", "ABC123"))
    }

    @Test
    fun `pattern invalidation continues past empty pages and unlinks on the caller thread`() {
        val params = ScanParams().match("home:hot:*").count(2000)
        every { redis.scan("0", params) } returns ScanResult("9", emptyList())
        every { redis.scan("9", params) } returns ScanResult("0", listOf("home:hot:1", "home:hot:2"))
        val caller = Thread.currentThread()
        every { redis.unlink("home:hot:1", "home:hot:2") } answers {
            assertSame(caller, Thread.currentThread())
            2L
        }

        cache.removeCacheByPattern("home:hot:*")

        verify { redis.unlink("home:hot:1", "home:hot:2") }
    }
}
