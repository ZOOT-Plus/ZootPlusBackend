package plus.maa.backend.config

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.cache.caffeine.CaffeineCacheManager
import java.time.Duration

class CacheConfigTest {
    private val name = CacheConfig.ARK_LEVEL_SNAPSHOTS_V2

    private fun customizer() = CacheConfig().arkLevelV2CacheCustomizer()

    private fun staticManager(vararg names: String): CaffeineCacheManager = CaffeineCacheManager().apply {
        setCaffeine(Caffeine.newBuilder())
        setCacheNames(names.toList())
    }

    private fun snapshotTtlOf(manager: CaffeineCacheManager): Duration? = (manager.getCache(name)!!.nativeCache as Cache<*, *>)
        .policy()
        .expireAfterWrite()
        .map { it.expiresAfter }
        .orElse(null)

    @Test
    fun registersCacheWithIndependentTtlWhenStaticListLacksIt() {
        val manager = staticManager("arkLevel", "arkLevelInfos", "copilotPage")

        customizer().customize(manager)

        assertNotNull(manager.getCache(name), "新缓存名必须可用（否则端点 500）")
        assertEquals(
            CacheConfig.SNAPSHOT_CACHE_TTL,
            snapshotTtlOf(manager),
            "TTL 须独立于全局 spec，否则写路径主动失效换不来长缓存",
        )
        assertTrue(
            manager.cacheNames.containsAll(listOf("arkLevel", "arkLevelInfos", "copilotPage")),
            "原有缓存名不应丢失，实际 ${manager.cacheNames}",
        )
    }

    @Test
    fun doesNotTouchExistingCachesWhenRegistering() {
        // 重建同名缓存会丢失已有条目，因此校验对象身份。
        val existing = listOf("arkLevel", "arkLevelInfos", "copilotPage")
        val manager = staticManager(*existing.toTypedArray())
        val before = existing.associateWith { manager.getCache(it) }

        customizer().customize(manager)

        existing.forEach { cacheName ->
            assertSame(before[cacheName], manager.getCache(cacheName), "既有缓存 $cacheName 的对象不应被重建")
        }
        assertNotNull(manager.getCache(name), "新缓存名应已补上")
        assertTrue(
            manager.cacheNames.containsAll(existing + name),
            "注册后名单应同时含既有名字与新名字，实际 ${manager.cacheNames}",
        )
    }

    @Test
    fun leavesDynamicModeAlone() {
        val manager = CaffeineCacheManager().apply { setCaffeine(Caffeine.newBuilder()) }

        customizer().customize(manager)

        assertEquals(CacheConfig.SNAPSHOT_CACHE_TTL, snapshotTtlOf(manager))
        assertNotNull(manager.getCache("someOtherNameNotConfiguredAnywhere"), "动态创建能力不得被关闭")
    }

    @Test
    fun degradesToDefaultSpecWhenNameAlreadyListed() {
        val manager = staticManager("arkLevel", name)
        val preExisting = manager.getCache(name)

        customizer().customize(manager)

        assertSame(preExisting, manager.getCache(name), "已物化的缓存对象不得被重建")
        assertNull(snapshotTtlOf(manager), "默认 spec 无 expireAfterWrite，说明不是兜底注册的独立 TTL")
    }

    @Test
    fun staticManagerStillRefusesUnregisteredNames() {
        val manager = staticManager("arkLevel")

        assertNull(manager.getCache("notRegistered"), "静态名单下未登记的名字取不到缓存")

        customizer().customize(manager)
        assertNotNull(manager.getCache(name))
        assertNull(manager.getCache("notRegistered"), "兜底只补自己的名字，不改变静态模式的语义")
    }
}
