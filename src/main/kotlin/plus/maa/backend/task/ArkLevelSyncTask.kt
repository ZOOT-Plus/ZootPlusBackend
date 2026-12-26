package plus.maa.backend.task

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.LevelNameRepairSource
import plus.maa.backend.service.level.UpdatedAtBackfillSource

class ArkLevelSyncTask(
    arkLevelService: ArkLevelService,
    scope: CoroutineScope,
) {
    private val levelSync = BackgroundTask(scope, "同步地图") {
        arkLevelService.syncLevelData()
    }

    private val openStatus = BackgroundTask(scope, "更新关卡开放状态") {
        // 两种开放状态独立更新；任一失败都不能阻止每日回填。
        supervisorScope {
            launch { arkLevelService.updateActivitiesOpenStatus() }
            launch { arkLevelService.updateCrisisV2OpenStatus() }
        }
        arkLevelService.repairMissingActivityNames(LevelNameRepairSource.DAILY)
        arkLevelService.backfillUpdatedAt(UpdatedAtBackfillSource.DAILY)
    }

    private val nameRepair = BackgroundTask(scope, "启动回填活动名") {
        arkLevelService.repairMissingActivityNames(LevelNameRepairSource.STARTUP)
    }

    private val updatedAtBackfill = BackgroundTask(scope, "启动回填关卡更新时间") {
        arkLevelService.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)
    }

    fun syncArkLevels() = levelSync.start()

    fun updateOpenStatus() = openStatus.start()

    fun repairMissingActivityNamesOnStartup() = nameRepair.start()

    fun backfillUpdatedAtOnStartup() = updatedAtBackfill.start()
}
