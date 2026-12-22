package plus.maa.backend.task

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.GithubBackup
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.model.CopilotSetStatus
import java.time.LocalDateTime
import kotlin.time.TimeSource

private val log = KotlinLogging.logger { }

class CopilotBackupTask(
    private val config: MaaCopilotProperties,
    private val copilotRepository: CopilotRepository,
    private val levelService: ArkLevelService,
    private val github: GithubRepository,
    scope: CoroutineScope,
    private val blockingIo: CoroutineDispatcher,
) {
    private val backupTask = BackgroundTask(scope, "作业备份", ::runBackup)

    fun backupCopilots(): Boolean {
        val backup = config.backup
        if (backup.disabled) return false
        if (backup.token.isBlank() || backup.repository == null || backup.branch.isBlank()) {
            log.warn { "Copilot backup requires a GitHub repository, branch and dedicated token" }
            return false
        }
        return backupTask.start()
    }

    internal suspend fun runBackup() {
        val start = TimeSource.Monotonic.markNow()
        val files = backupFiles()
        if (files.isEmpty()) return
        val backup = config.backup
        val result = GithubBackup(github, backup).publish(files) ?: return
        log.info {
            "作业备份成功：${backup.repository}:${backup.branch}，${result.changeCount} 项变更，" +
                "耗时 ${start.elapsedNow().inWholeMilliseconds} ms，提交 ${result.commit}"
        }
    }

    private suspend fun backupFiles() = withContext(blockingIo) {
        val since = LocalDateTime.now().minusDays(60)
        val files = mutableMapOf<Long, GithubBackup.File?>()
        for (copilot in copilotRepository.findAllByUploadTimeAfterOrDeleteTimeAfter(since, since)) {
            ensureActive()
            val id = copilot.copilotId
            if (copilot.delete || copilot.status == CopilotSetStatus.PRIVATE) {
                files[id] = null
                continue
            }
            val level = levelService.findByLevelIdFuzzy(copilot.stageName) ?: continue
            val path = listOf(level.catOne, level.catTwo, level.catThree, "$id.json")
                .joinToString("/") { it.toString() }.split('/').filter { it.isNotEmpty() }
            require(path.none { it == "." || it == ".." || it.equals(".git", ignoreCase = true) })
            files[id] = GithubBackup.File(path.joinToString("/"), copilot.content)
        }
        files
    }
}
