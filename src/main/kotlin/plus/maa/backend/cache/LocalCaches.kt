package plus.maa.backend.cache

import com.github.benmanes.caffeine.cache.Caffeine
import plus.maa.backend.cache.transfer.CopilotInnerCacheInfo
import java.time.Duration

class LocalCaches {
    val copilots = cache().build<Long, CopilotInnerCacheInfo?>()
    val userNames = cache().build<Long, String>()
    val commentCounts = cache().build<Long, Long>()

    private fun cache() = Caffeine.newBuilder()
        .recordStats()
        .expireAfterAccess(Duration.ofDays(3))
        .maximumSize(5000)
}
