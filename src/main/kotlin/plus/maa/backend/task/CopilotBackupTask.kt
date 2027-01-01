package plus.maa.backend.task

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import plus.maa.backend.config.external.CopilotBackup
import plus.maa.backend.repository.ArkLevelRepository
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.GithubBackup
import plus.maa.backend.repository.GithubRepository
import java.time.LocalDateTime
import kotlin.time.TimeSource

private val log = KotlinLogging.logger { }

class CopilotBackupTask(
    private val backup: CopilotBackup,
    private val copilotRepository: CopilotRepository,
    private val levelRepository: ArkLevelRepository,
    private val github: GithubRepository,
    private val scope: CoroutineScope,
    private val blockingIo: CoroutineDispatcher,
) {
    enum class Start { ACCEPTED, BUSY, DISABLED }

    @Serializable
    enum class State { IDLE, RUNNING, SUCCEEDED, FAILED }

    @Serializable
    data class BackupStatus(
        val state: State,
        val full: Boolean,
        val scanned: Int = 0,
        val written: Int = 0,
        val removed: Int = 0,
        val unclassified: Int = 0,
        val preservedOrphans: Int? = null,
        val commit: String? = null,
    )

    @Volatile
    var status = BackupStatus(State.IDLE, full = false)
        private set

    fun backupCopilots(): Boolean = start(full = false) == Start.ACCEPTED

    fun startFullBackup(): Start = start(full = true)

    // cron、增量和全量 Webhook 共享同一个任务槽；提交协程前即占用。
    @Synchronized
    private fun start(full: Boolean): Start {
        if (backup.disabled || !scope.isActive) return Start.DISABLED
        if (backup.token.isBlank() || backup.repository == null || backup.branch.isBlank()) {
            log.warn { "Copilot backup requires a GitHub repository, branch and dedicated token" }
            return Start.DISABLED
        }
        if (status.state == State.RUNNING) return Start.BUSY
        status = BackupStatus(State.RUNNING, full)
        val handler = CoroutineExceptionHandler { _, error -> log.error(error) { "作业备份失败，full=$full" } }
        var result: BackupStatus? = null
        scope.launch(handler) {
            result = runBackup(full)
        }.invokeOnCompletion {
            // 应用停机时，协程也可能在执行第一行代码前就被取消。
            status = result ?: BackupStatus(State.FAILED, full)
        }
        return Start.ACCEPTED
    }

    internal suspend fun runBackup(full: Boolean = false): BackupStatus {
        val start = TimeSource.Monotonic.markNow()
        val since = if (full) null else LocalDateTime.now().minusDays(60)
        var scanned = 0
        var unclassified = 0
        val files = flow {
            val paths = CopilotBackupPaths(withContext(blockingIo) { levelRepository.findAll() })
            var afterId = 0L
            do {
                // 每次查询结束即释放连接；上传 Git Tree 时不占用数据库连接。
                val rows = withContext(blockingIo) { copilotRepository.findBackupPage(afterId, since, PAGE_SIZE) }
                for (row in rows) {
                    val file = row.content?.let { content ->
                        val dir = paths.directory(row.stageName) ?: "未分类".also { unclassified++ }
                        GithubBackup.File("$dir/${row.copilotId}.json", content)
                    }
                    emit(row.copilotId to file)
                    afterId = row.copilotId
                    scanned++
                }
            } while (rows.size == PAGE_SIZE)
        }
        val result = GithubBackup(github, backup).publish(files)
        val completed = BackupStatus(
            State.SUCCEEDED,
            full,
            scanned,
            result.written,
            result.removed,
            unclassified,
            if (full) result.remainingIds else null,
            result.commit,
        )
        log.info { "作业备份完成：${backup.repository}:${backup.branch}，$completed，耗时 ${start.elapsedNow().inWholeMilliseconds} ms" }
        return completed
    }

    private companion object {
        const val PAGE_SIZE = 500
    }
}
