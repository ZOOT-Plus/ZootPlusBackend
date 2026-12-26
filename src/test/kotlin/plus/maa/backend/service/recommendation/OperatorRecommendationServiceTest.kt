package plus.maa.backend.service.recommendation

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.repository.ArkLevelRepository
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.RatingRepository
import plus.maa.backend.repository.RecommendationSnapshotRepository
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.gamedata.ArkCharacter
import plus.maa.backend.service.level.ArkGameDataHolder
import plus.maa.backend.service.level.ArkLevelService
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertFailsWith

class OperatorRecommendationServiceTest {
    private val copilot = mockk<CopilotRepository>()
    private val ratings = mockk<RatingRepository>()
    private val levels = mockk<ArkLevelRepository>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val levelService = mockk<ArkLevelService> {
        coEvery { gameData() } returns mockk()
    }
    private val snapshots = mockk<RecommendationSnapshotRepository>()
    private val operator = RecommendationOperator("char_103_angel", "能天使", "Sniper", 6)
    private val time = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).withNano(0)
    private val row = CopilotEntity(
        copilotId = 1,
        stageName = "s1",
        firstUploadTime = time.minusDays(10),
        likeCount = 90,
        dislikeCount = 10,
        content = """{"stage_name":"s1","opers":[{"name":"能天使","skill":3,"requirements":{"elite":2,"level":60,"skill_level":10}}]}""",
    )
    private val catalog = listOf(ArkLevelEntity(stageId = "s1", levelId = "main/s1", catOne = "主题曲", catTwo = "第一章"))
    private val evidence = RecommendationEngine(listOf(operator)).prepare(listOf(RecommendationInput(row)), catalog)
    private val query = RecommendationQuery(stageId = "s1")

    @AfterEach
    fun stop() = scope.cancel()

    private fun service(blockingIo: CoroutineDispatcher = Dispatchers.IO) =
        OperatorRecommendationService(copilot, ratings, levels, levelService, snapshots, scope, blockingIo)

    private fun persisted(at: LocalDateTime = time) {
        every { snapshots.generatedAt() } returns at
        every { snapshots.load(at) } returns evidence
        every { snapshots.loadStages(any()) } returns evidence.stages
        every { snapshots.rebuildIfNeeded(any(), any()) } returns false
    }

    @Test
    fun `restarts reuse persisted evidence without reading or parsing original operations`() = runTest {
        persisted()
        val first = service().recommend(query)
        assertEquals(1, first.recommendations.size)
        assertEquals(first, service().recommend(query))
        verify(exactly = 2) { snapshots.load(time) }
        verify(exactly = 0) { copilot.findPublicRecommendationPage(any(), any()) }
        coVerify(exactly = 0) { levelService.gameData() }
    }

    @Test
    fun `equivalent filters reuse a hot result without rereading evidence or its version`() = runTest {
        persisted()
        val service = service()
        val first = service.recommend(query)
        assertSame(first, service.recommend(query.copy(stageId = " s1 ", category = "", activity = " ", days = 0)))
        assertSame(first, service.recommend(query.copy(stageId = " MAIN/S1 ")))
        verify(exactly = 1) { snapshots.generatedAt() }
        verify(exactly = 1) { snapshots.load(time) }
        val different = service.recommend(query.copy(minOperationCount = 1))
        assertEquals(listOf("s1"), different.stages.map { it.id })
        assertEquals(first.recommendations, different.recommendations)
    }

    @Test
    fun `shared stage ids preserve alias scope and the callers parent filters`() = runTest {
        persisted()
        val mixed = evidence.copy(
            stages = evidence.stages + evidence.stages.single().copy(
                levelId = "activities/s1",
                category = "活动",
                activity = "限时活动",
                permanent = false,
            ),
            families = evidence.families + evidence.families.single().copy(stage = 1),
        )
        every { snapshots.loadStages(time) } returns mixed.stages
        every { snapshots.load(time) } returns mixed
        val service = service()
        assertEquals(2, service.recommend(query).operationCount)
        assertEquals(1, service.recommend(query.copy(stageId = "MAIN/S1")).operationCount)
        val focused = service.recommend(query.copy(category = "活动", activity = "限时活动"))
        assertEquals(1, focused.operationCount)
        assertSame(focused, service.recommend(query.copy(category = " 活动 ", activity = " 限时活动 ")))
    }

    @Test
    fun `invalid presets and incompatible filters cannot trigger a full evidence load`() = runTest {
        persisted()
        val service = service()
        listOf(
            query.copy(days = 91),
            query.copy(coverage = 0.81),
            query.copy(coverage = Double.NaN),
            query.copy(minOperationCount = 6),
            query.copy(category = "unknown"),
            query.copy(activity = "unknown"),
            query.copy(stageId = "unknown"),
        ).forEach { invalid ->
            val error = assertFailsWith<MaaResultException> { service.recommend(invalid) }
            assertEquals(MaaStatusCode.INVALID_RECOMMENDATION_FILTER, error.status)
        }
        verify(exactly = 0) { snapshots.load(any()) }
    }

    @Test
    fun `permanent queries ignore irrelevant windows and closed status in cache keys`() = runTest {
        persisted()
        val service = service()
        val first = service.recommend(query.copy(scope = RecommendationScope.PERMANENT))
        assertSame(first, service.recommend(query.copy(scope = RecommendationScope.PERMANENT, days = 365, includeClosed = true)))
        verify(exactly = 1) { snapshots.load(time) }
    }

    @Test
    fun `uncached queries have bounded concurrency and identical queries share one load`() = runTest {
        persisted()
        val service = service()
        val cached = service.recommend(query)
        val entered = Semaphore(0)
        val release = CountDownLatch(1)
        every { snapshots.load(time) } answers {
            entered.release()
            check(release.await(10, SECONDS))
            evidence
        }
        val first = async(Dispatchers.IO) { service.recommend(query.copy(coverage = 0.6)) }
        val second = async(Dispatchers.IO) { service.recommend(query.copy(coverage = 0.9)) }
        try {
            assertTrue(entered.tryAcquire(2, 5, SECONDS))
            val identical = async(Dispatchers.IO) { service.recommend(query.copy(coverage = 0.6)) }
            val third = async(Dispatchers.IO) { service.recommend(query.copy(minOperationCount = 1)) }
            assertFalse(entered.tryAcquire(100, MILLISECONDS))
            assertSame(cached, service.recommend(query))
            release.countDown()
            assertSame(first.await(), identical.await())
            assertEquals(1, second.await().recommendations.size)
            assertEquals(1, third.await().recommendations.size)
        } finally {
            release.countDown()
        }
        verify(exactly = 4) { snapshots.load(time) }
    }

    @Test
    fun `first build publishes compact evidence from public operations`() = runTest {
        every { snapshots.loadStages(any()) } returns evidence.stages
        every { copilot.findPublicRecommendationPage(0, 1000) } returns listOf(row)
        every { copilot.findPublicRecommendationPage(1, 1000) } returns emptyList()
        every { ratings.latestPositiveCopilotTimes(any()) } returns emptyMap()
        every { levels.findAllOrdered() } returns catalog
        coEvery { levelService.gameData() } returns ArkGameDataHolder(
            emptyMap(),
            emptyMap(),
            emptyMap(),
            mapOf("angel" to ArkCharacter("能天使", "SNIPER", 5).apply { id = operator.id }),
            emptyMap(),
            emptyMap(),
        )

        val persisted = AtomicReference<RecommendationEvidence?>()
        every { snapshots.generatedAt() } answers { if (persisted.get() == null) null else time }
        every { snapshots.load(time) } answers { persisted.get() }
        every { snapshots.rebuildIfNeeded(any(), any()) } answers {
            persisted.set(secondArg<() -> RecommendationEvidence>().invoke())
            true
        }
        val service = service()
        assertEquals(1, service.recommend(query).recommendations.size)
        assertEquals(1, persisted.get()!!.families.single().operationCount)
        verify(exactly = 1) { copilot.findPublicRecommendationPage(0, 1000) }
    }

    @Test
    fun `cancelling one cold request does not cancel the rebuild for another waiter`() = runTest {
        persisted()
        every { snapshots.generatedAt() } returns null andThen time
        val data = CompletableDeferred<ArkGameDataHolder>()
        coEvery { levelService.gameData() } coAnswers { withTimeout(5_000) { data.await() } }
        val service = service(StandardTestDispatcher(testScheduler))
        val first = async { service.recommend(query) }
        val second = async { service.recommend(query) }
        testScheduler.runCurrent()
        verify(exactly = 1) { snapshots.generatedAt() }

        first.cancelAndJoin()
        data.complete(mockk())
        assertEquals(1, second.await().recommendations.size)
        verify(exactly = 1) { snapshots.rebuildIfNeeded(any(), any()) }
    }

    @Test
    fun `stopping the application cancels a rebuild before it takes the database lock`() = runTest {
        val entered = CountDownLatch(1)
        coEvery { levelService.gameData() } coAnswers {
            entered.countDown()
            awaitCancellation()
        }
        val pending = service().rebuild()
        assertTrue(entered.await(5, SECONDS))
        scope.cancel()
        assertFailsWith<CancellationException> { pending.await() }
        verify(exactly = 0) { snapshots.rebuildIfNeeded(any(), any()) }
    }

    @Test
    fun `daily rebuild is coalesced while old cached and uncached queries remain readable`() = runTest {
        persisted()
        val service = service()
        val cached = service.recommend(query)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val freshTime = time.plusSeconds(1)
        every { snapshots.load(freshTime) } returns evidence.copy(families = emptyList())
        every { snapshots.rebuildIfNeeded(any(), any()) } answers {
            entered.countDown()
            check(release.await(10, SECONDS))
            every { snapshots.generatedAt() } returns freshTime
            true
        }
        val pending = service.rebuild()
        try {
            assertTrue(entered.await(5, SECONDS))
            assertSame(pending, service.rebuild())
            assertSame(cached, service.recommend(query))
            assertEquals(1, service.recommend(query.copy(coverage = 0.9)).recommendations.size)
        } finally {
            release.countDown()
            pending.await()
        }
        assertTrue(service.recommend(query).recommendations.isEmpty())
        verify(exactly = 1) { snapshots.rebuildIfNeeded(any(), any()) }
    }

    @Test
    fun `old data is served during a failed rebuild and retry is limited by the version cache`() = runTest {
        persisted(time.minusDays(3))
        every { snapshots.rebuildIfNeeded(any(), any()) } throws IllegalStateException("build failed")
        val service = service()
        val result = service.recommend(query)
        assertEquals(time.minusDays(3).toString(), result.generatedAt)
        verify(timeout = 5000) { snapshots.rebuildIfNeeded(any(), any()) }
        assertSame(result, service.recommend(query))
        assertEquals(1, service.recommend(query.copy(coverage = 0.9)).recommendations.size)
        verify(exactly = 1) { snapshots.rebuildIfNeeded(any(), any()) }
    }

    @Test
    fun `cold build failures are reported and a later rebuild restores service`() = runTest {
        every { snapshots.generatedAt() } returns null
        every { snapshots.rebuildIfNeeded(any(), any()) } throws IllegalStateException("database unavailable")
        val service = service()
        assertFailsWith<IllegalStateException> { service.recommend(query) }
        persisted()
        service.rebuild().await()
        assertEquals(1, service.recommend(query).recommendations.size)
    }

    @Test
    fun `replacement before catalog lookup retries without loading mismatched evidence`() = runTest {
        persisted()
        val freshTime = time.plusSeconds(1)
        every { snapshots.loadStages(time) } answers {
            every { snapshots.generatedAt() } returns freshTime
            null
        }
        every { snapshots.load(freshTime) } returns evidence
        assertEquals(freshTime.toString(), service().recommend(query).generatedAt)
        verify(exactly = 0) { snapshots.load(time) }
        verify(exactly = 1) { snapshots.load(freshTime) }
    }

    @Test
    fun `replacement between version lookup and evidence read reloads the current version`() = runTest {
        persisted()
        val freshTime = time.plusSeconds(1)
        every { snapshots.load(time) } answers {
            every { snapshots.generatedAt() } returns freshTime
            null
        }
        every { snapshots.load(freshTime) } returns evidence
        val result = service().recommend(query)
        assertEquals(freshTime.toString(), result.generatedAt)
        verify(exactly = 1) { snapshots.load(time) }
        verify(exactly = 1) { snapshots.load(freshTime) }
    }

    @Test
    fun `in flight old calculations cannot populate the new generation cache`() = runTest {
        persisted()
        val service = service()
        val cached = service.recommend(query)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        every { snapshots.load(time) } answers {
            entered.countDown()
            check(release.await(10, SECONDS))
            evidence
        }
        val freshTime = time.plusSeconds(1)
        every { snapshots.load(freshTime) } returns evidence.copy(families = emptyList())
        every { snapshots.rebuildIfNeeded(any(), any()) } answers {
            every { snapshots.generatedAt() } returns freshTime
            true
        }
        val pending = async(Dispatchers.IO) { service.recommend(query.copy(coverage = 0.9)) }
        try {
            assertTrue(entered.await(5, SECONDS))
            assertSame(cached, service.recommend(query))
            service.rebuild().await()
        } finally {
            release.countDown()
        }
        assertEquals(1, pending.await().recommendations.size)
        assertTrue(service.recommend(query).recommendations.isEmpty())
        assertTrue(service.recommend(query.copy(coverage = 0.9)).recommendations.isEmpty())
    }
}
