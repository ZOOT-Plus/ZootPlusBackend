package plus.maa.backend.controller.response

import com.github.benmanes.caffeine.cache.stats.CacheStats
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Properties
import kotlin.math.roundToLong

@Serializable
data class CacheStatInfo(
    val hitRate: Double,
    val missRate: Double,
    val hitCount: Long,
    val missCount: Long,
    val loadCount: Long,
    val evictionCount: Long,
    // 平均加载时间（微秒）
    val averageLoadPenalty: Long,
) {
    companion object {
        fun CacheStats.covert(): CacheStatInfo {
            return CacheStatInfo(
                hitRate(),
                missRate(),
                hitCount(),
                missCount(),
                loadCount(),
                evictionCount(),
                (averageLoadPenalty() / 1000L).roundToLong(),
            )
        }
    }
}

@Serializable
data class MaaSystemInfo(
    val title: String,
    val description: String,
    val version: String,
    val git: GitInfo,
) {
    constructor(title: String, description: String, version: String, git: Properties) : this(
        title,
        description,
        version,
        GitInfo(
            branch = git.getProperty("git.branch") ?: "unknown",
            commitId = git.getProperty("git.commit.id") ?: "unknown",
            shortCommitId = git.getProperty("git.commit.id.abbrev") ?: "unknown",
            commitTime = git.getProperty("git.commit.time")?.let {
                Instant.from(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ").parse(it))
            } ?: Instant.now(),
        ),
    )

    @Serializable
    data class GitInfo(
        val branch: String,
        val commitId: String,
        val shortCommitId: String,
        @Contextual
        val commitTime: Instant,
    )
}
