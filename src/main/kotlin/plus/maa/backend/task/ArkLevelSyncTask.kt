package plus.maa.backend.task

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.LevelNameRepairSource
import plus.maa.backend.service.level.UpdatedAtBackfillSource
import java.util.concurrent.atomic.AtomicBoolean

@Component
class ArkLevelSyncTask(
    private val arkLevelService: ArkLevelService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val levelSyncing = AtomicBoolean(false)
    private val openStatusSyncing = AtomicBoolean(false)
    private val nameRepairing = AtomicBoolean(false)
    private val updatedAtBackfilling = AtomicBoolean(false)

    @Scheduled(cron = $$"${maa-copilot.task-cron.ark-level:-}", zone = "Asia/Shanghai")
    fun syncArkLevels() = atomRun(levelSyncing) {
        arkLevelService.syncLevelData()
    }

    /** 每日重试一次，降低网络波动对后续热度计算的影响。 */
    @Scheduled(cron = "0 0-15/15 4 * * ?", zone = "Asia/Shanghai")
    fun updateOpenStatus() = atomRun(openStatusSyncing) {
        try {
            // 隔离子任务失败，避免父协程被取消后 finally 中的回填无法挂起。
            supervisorScope {
                awaitAll(
                    async { arkLevelService.updateActivitiesOpenStatus() },
                    async { arkLevelService.updateCrisisV2OpenStatus() },
                )
            }
        } finally {
            // 回填不能依赖默认停用的地图同步任务。
            arkLevelService.repairMissingActivityNames(LevelNameRepairSource.DAILY)
            arkLevelService.backfillUpdatedAt(UpdatedAtBackfillSource.DAILY)
        }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun repairMissingActivityNamesOnStartup() = atomRun(nameRepairing) {
        arkLevelService.repairMissingActivityNames(LevelNameRepairSource.STARTUP)
    }

    @EventListener(ApplicationReadyEvent::class)
    fun backfillUpdatedAtOnStartup() = atomRun(updatedAtBackfilling) {
        arkLevelService.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)
    }

    private fun atomRun(atom: AtomicBoolean, block: suspend CoroutineScope.() -> Unit): Boolean {
        val permitted = atom.compareAndSet(false, true)
        if (permitted) {
            scope.launch {
                try {
                    block()
                } finally {
                    atom.set(false)
                }
            }
        }
        return permitted
    }
}
