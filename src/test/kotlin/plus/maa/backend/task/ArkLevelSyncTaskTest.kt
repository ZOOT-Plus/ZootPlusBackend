package plus.maa.backend.task

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.LevelNameRepairSource
import plus.maa.backend.service.level.LevelNameRepairStat
import plus.maa.backend.service.level.UpdatedAtBackfillSource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS

class ArkLevelSyncTaskTest {
    private val service = mockk<ArkLevelService>(relaxed = true)
    private val task = ArkLevelSyncTask(service)

    @Test
    fun failedStatusUpdateStillAllowsDailyRepairsToResume() {
        coEvery { service.updateCrisisV2OpenStatus() } throws IllegalStateException("snapshot unavailable")
        coEvery { service.repairMissingActivityNames(LevelNameRepairSource.DAILY) } coAnswers {
            // 真正挂起，避免已取消的协程仅进入桩就被判为成功。
            withContext(Dispatchers.IO) { LevelNameRepairStat(0, 0, 0, 0) }
        }

        assertTrue(task.updateOpenStatus())
        coVerify(timeout = 5000) {
            service.repairMissingActivityNames(LevelNameRepairSource.DAILY)
            service.backfillUpdatedAt(UpdatedAtBackfillSource.DAILY)
        }
    }

    @Test
    fun overlappingTriggersRunOnlyOneStatusUpdateAndRepair() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        coEvery { service.updateActivitiesOpenStatus() } coAnswers {
            entered.countDown()
            withContext(Dispatchers.IO) { check(release.await(5, SECONDS)) }
        }

        assertTrue(task.updateOpenStatus())
        try {
            assertTrue(entered.await(5, SECONDS))
            assertFalse(task.updateOpenStatus())
        } finally {
            release.countDown()
        }
        coVerify(timeout = 5000, exactly = 1) { service.backfillUpdatedAt(UpdatedAtBackfillSource.DAILY) }
        coVerify(exactly = 1) {
            service.updateActivitiesOpenStatus()
            service.updateCrisisV2OpenStatus()
            service.repairMissingActivityNames(LevelNameRepairSource.DAILY)
        }
    }
}
