package plus.maa.backend.controller

import com.github.benmanes.caffeine.cache.stats.CacheStats
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable
import org.springframework.boot.info.BuildProperties
import org.springframework.boot.info.GitProperties
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.controller.SystemController.CacheStatInfo.Companion.covert
import plus.maa.backend.controller.response.MaaResult
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong
import plus.maa.backend.cache.InternalComposeCache as Cache

@Tag(name = "System", description = "系统管理接口")
@RequestMapping("")
@RestController
class SystemController(
    private val properties: MaaCopilotProperties,
    private val gitProperties: GitProperties,
    private val buildProperties: BuildProperties,
) {
    @Operation(summary = "检查服务是否就绪", description = "检查服务是否就绪")
    @ApiResponse(responseCode = "200", description = "服务运行提示，响应会延迟一秒")
    @GetMapping("/")
    fun test(): CompletableFuture<MaaResult<Nothing>> = CompletableFuture.supplyAsync(
        { MaaResult.success("Maa Copilot Server is Running", null) },
        CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS),
    )

    @Operation(summary = "获取服务版本", description = "获取服务版本")
    @ApiResponse(responseCode = "200", description = "构建版本和 Git 提交信息")
    @GetMapping("version")
    fun getSystemVersion(): MaaResult<MaaSystemInfo> {
        val info = properties.info
        val systemInfo = MaaSystemInfo(info.title, info.description, checkNotNull(buildProperties.version), gitProperties)
        return MaaResult.success(systemInfo)
    }

    @Operation(summary = "返回进程内缓存统计信息", description = "返回进程内缓存统计信息")
    @ApiResponse(responseCode = "200", description = "按缓存名称分组的命中、加载和淘汰统计")
    @GetMapping("/cache/stat")
    fun getIntraProcessCacheStat(): MaaResult<Map<String, CacheStatInfo>> {
        val ret = mapOf(
            "copilot" to Cache.getCopilotCacheStat().covert(),
            "user" to Cache.getMaaUserCacheStat().covert(),
            "commentCount" to Cache.getCommentCountStat().covert(),
        )
        return MaaResult.success(ret)
    }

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
        constructor(title: String, description: String, version: String, gitProperties: GitProperties) : this(
            title,
            description,
            version,
            GitInfo(
                branch = gitProperties.branch ?: "unknown",
                commitId = gitProperties.commitId ?: "unknown",
                shortCommitId = gitProperties.shortCommitId ?: "unknown",
                commitTime = gitProperties.commitTime ?: Instant.now(),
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
}
