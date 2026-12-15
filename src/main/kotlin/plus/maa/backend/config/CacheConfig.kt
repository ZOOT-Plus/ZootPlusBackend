package plus.maa.backend.config

import com.github.benmanes.caffeine.cache.Caffeine
import org.springframework.boot.cache.autoconfigure.CacheManagerCustomizer
import org.springframework.cache.caffeine.CaffeineCacheManager
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

/** 用 cacheNames 检查，避免 getCache 在动态模式下先创建使用全局 TTL 的缓存。 */
@Configuration
class CacheConfig {
    @Bean
    fun arkLevelV2CacheCustomizer() = CacheManagerCustomizer<CaffeineCacheManager> { cacheManager ->
        if (ARK_LEVEL_SNAPSHOTS_V2 !in cacheManager.cacheNames) {
            cacheManager.registerCustomCache(
                ARK_LEVEL_SNAPSHOTS_V2,
                Caffeine.newBuilder().expireAfterWrite(SNAPSHOT_CACHE_TTL).build(),
            )
        }
    }

    companion object {
        const val ARK_LEVEL_SNAPSHOTS_V2 = "arkLevelSnapshotsV2"

        /** 除同步事件外，还需定期重算滚动的 lite 窗口。 */
        val SNAPSHOT_CACHE_TTL: Duration = Duration.ofHours(1)
    }
}
