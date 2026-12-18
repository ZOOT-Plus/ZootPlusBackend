package plus.maa.backend.task

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.GithubBackup
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.model.CopilotSetStatus
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.TimeSource

private val log = KotlinLogging.logger { }

@Component
class CopilotBackupTask(
    private val config: MaaCopilotProperties,
    private val copilotRepository: CopilotRepository,
    private val levelService: ArkLevelService,
    private val github: GithubRepository,
) {
    private val running = AtomicBoolean()

    @Scheduled(cron = $$"${maa-copilot.task-cron.copilot-update:-}", zone = "Asia/Shanghai")
    fun backupCopilots(): Boolean {
        val backup = config.backup
        if (backup.disabled) return false
        if (backup.token.isBlank() || backup.repository == null || backup.branch.isBlank()) {
            log.warn { "Copilot backup requires a GitHub repository, branch and dedicated token" }
            return false
        }
        if (!running.compareAndSet(false, true)) return false
        Thread.startVirtualThread {
            try {
                runBlocking { runBackup() }
            } catch (e: Exception) {
                log.error(e) { "Copilot backup failed" }
            } finally {
                running.set(false)
            }
        }
        return true
    }

    internal suspend fun runBackup() {
        val start = TimeSource.Monotonic.markNow()
        val since = LocalDateTime.now().minusDays(60)
        val files = mutableMapOf<Long, GithubBackup.File?>()
        for (copilot in copilotRepository.findAllByUploadTimeAfterOrDeleteTimeAfter(since, since)) {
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
        if (files.isEmpty()) return
        val backup = config.backup
        val result = GithubBackup(github, backup).publish(files) ?: return
        log.info {
            "作业备份成功：${backup.repository}:${backup.branch}，${result.changeCount} 项变更，" +
                "耗时 ${start.elapsedNow().inWholeMilliseconds} ms，提交 ${result.commit}"
        }
    }
}
