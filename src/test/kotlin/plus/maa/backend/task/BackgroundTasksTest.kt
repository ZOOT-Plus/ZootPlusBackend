package plus.maa.backend.task

import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import plus.maa.backend.config.external.TaskCron
import plus.maa.backend.service.recommendation.OperatorRecommendationService
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundTasksTest {
    private val levels = mockk<ArkLevelSyncTask>(relaxed = true)
    private val backup = mockk<CopilotBackupTask>(relaxed = true)
    private val scores = mockk<CopilotScoreRefreshTask>(relaxed = true)
    private val setScores = mockk<CopilotSetScoreRefreshTask>(relaxed = true)
    private val recommendations = mockk<OperatorRecommendationService>(relaxed = true)
    private val start = Instant.parse("2026-01-03T15:59:59.500123Z")

    private fun TestScope.prepareTimers(cron: TaskCron = TaskCron()): Job {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = CoroutineScope(SupervisorJob(backgroundScope.coroutineContext.job) + dispatcher)
        return app.prepareBackgroundTasks(cron, dispatcher, levels, backup, scores, setScores, recommendations) {
            start.plusMillis(testScheduler.currentTime)
        }
    }

    @Test
    fun disabledSyncKeepsStartupRepairsAndDailySchedulesInShanghai() = runTest {
        val status = mutableListOf<Long>()
        val top = mutableListOf<Long>()
        every { levels.updateOpenStatus() } answers {
            status += testScheduler.currentTime
            true
        }
        coEvery { scores.refreshTop100HotScores() } coAnswers {
            top += testScheduler.currentTime
            if (top.size == 1) error("offline")
        }
        val timers = prepareTimers()
        testScheduler.runCurrent()
        verify { levels wasNot Called }
        timers.start()
        testScheduler.runCurrent()
        verify(exactly = 1) {
            levels.repairMissingActivityNamesOnStartup()
            levels.backfillUpdatedAtOnStartup()
        }
        advanceTimeBy(500.milliseconds)
        verify(exactly = 0) { recommendations.refresh() }
        testScheduler.runCurrent()
        verify(exactly = 1) { recommendations.refresh() }
        advanceTimeBy(24.hours)
        verify(exactly = 0) {
            levels.syncArkLevels()
            backup.backupCopilots()
        }
        assertEquals(listOf(240, 255).map { it.minutes.inWholeMilliseconds + 500 }, status)
        assertEquals(listOf(8, 11, 14, 17, 20).map { it.hours.inWholeMilliseconds + 500 }, top)
        coVerify(exactly = 1) {
            scores.refreshHotScores()
            setScores.refresh()
        }
        timers.cancelAndJoin()
    }

    @Test
    fun stoppingTimersDoesNotInterruptQueuedScoreRefreshes() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { scores.refreshHotScores() } coAnswers { release.await() }
        val timers = prepareTimers()
        timers.start()
        advanceTimeBy(6.hours)
        coVerify(exactly = 1) { scores.refreshHotScores() }
        coVerify(exactly = 0) { setScores.refresh() }

        timers.cancelAndJoin()
        release.complete(Unit)
        testScheduler.runCurrent()
        coVerify(exactly = 1) { setScores.refresh() }
    }

    @Test
    fun configurableCronUsesSecondsAndSpringSundayNumberingAndStopsWithTimers() = runTest {
        val timers = prepareTimers(TaskCron("1,3 0 0 ? * 7", "2 0 0 * * SUN"))
        timers.start()
        advanceTimeBy(2_500.milliseconds)
        verify(exactly = 1) { levels.syncArkLevels() }
        verify(exactly = 0) { backup.backupCopilots() }
        advanceTimeBy(2_000.milliseconds)
        verify(exactly = 2) { levels.syncArkLevels() }
        verify(exactly = 1) { backup.backupCopilots() }
        timers.cancelAndJoin()
        advanceTimeBy(8.days)
        verify(exactly = 2) { levels.syncArkLevels() }
        verify(exactly = 1) { backup.backupCopilots() }
    }

    @Test
    fun invalidCronFailsBeforeAnyTaskStarts() = runTest {
        assertFailsWith<IllegalArgumentException> { prepareTimers(TaskCron("* * * * * *", "0 0 * * *")) }
        verify { levels wasNot Called }
    }
}
