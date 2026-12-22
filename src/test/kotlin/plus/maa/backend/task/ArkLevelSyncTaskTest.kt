package plus.maa.backend.task

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.LevelNameRepairSource
import plus.maa.backend.service.level.LevelNameRepairStat
import plus.maa.backend.service.level.UpdatedAtBackfillSource

class ArkLevelSyncTaskTest {
    private val service = mockk<ArkLevelService>(relaxed = true)

    @Test
    fun failedStatusUpdateStillAllowsDailyRepairsToResume() = runTest {
        val task = ArkLevelSyncTask(service, backgroundScope)
        coEvery { service.updateCrisisV2OpenStatus() } throws IllegalStateException("snapshot unavailable")
        coEvery { service.repairMissingActivityNames(LevelNameRepairSource.DAILY) } coAnswers {
            // 真正挂起，避免已取消的协程仅进入桩就被判为成功。
            yield()
            LevelNameRepairStat(0, 0, 0, 0)
        }

        assertTrue(task.updateOpenStatus())
        testScheduler.runCurrent()
        coVerify {
            service.repairMissingActivityNames(LevelNameRepairSource.DAILY)
            service.backfillUpdatedAt(UpdatedAtBackfillSource.DAILY)
        }
    }

    @Test
    fun overlappingTriggersRunOnlyOneStatusUpdateAndRepair() = runTest {
        val task = ArkLevelSyncTask(service, backgroundScope)
        val release = CompletableDeferred<Unit>()
        coEvery { service.updateActivitiesOpenStatus() } coAnswers { release.await() }

        assertTrue(task.updateOpenStatus())
        testScheduler.runCurrent()
        assertFalse(task.updateOpenStatus())
        release.complete(Unit)
        testScheduler.runCurrent()
        coVerify(exactly = 1) {
            service.updateActivitiesOpenStatus()
            service.updateCrisisV2OpenStatus()
            service.repairMissingActivityNames(LevelNameRepairSource.DAILY)
            service.backfillUpdatedAt(UpdatedAtBackfillSource.DAILY)
        }
        assertTrue(task.updateOpenStatus())
    }

    @Test
    fun cancellingTheApplicationStopsWorkAndRejectsNewTriggers() = runTest {
        val task = ArkLevelSyncTask(service, backgroundScope)
        val stopped = CompletableDeferred<Unit>()
        coEvery { service.updateActivitiesOpenStatus() } coAnswers {
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        assertTrue(task.updateOpenStatus())
        testScheduler.runCurrent()
        backgroundScope.cancel()
        testScheduler.runCurrent()
        assertTrue(stopped.isCompleted)
        assertFalse(task.syncArkLevels())
        coVerify(exactly = 0) { service.backfillUpdatedAt(any()) }
    }
}
