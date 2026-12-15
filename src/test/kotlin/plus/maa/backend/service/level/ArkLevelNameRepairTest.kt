package plus.maa.backend.service.level

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.entity.gamedata.ArkActivity
import plus.maa.backend.repository.entity.gamedata.ArkStage
import plus.maa.backend.repository.ktorm.ArkLevelRepository
import kotlin.time.Duration.Companion.hours

@OptIn(RedisCache.RedisCacheInternalApi::class)
class ArkLevelNameRepairTest : TestDbSupport() {
    private val repository = ArkLevelRepository(jdbi)
    private val redisCache = mockk<RedisCache>(relaxed = true)
    private val eventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)
    private val service = serviceWith(repository)
    private val activity = ArkLevelEntity(
        levelId = "activities/act1dp/level_act1dp_01",
        stageId = "act1dp_01",
        catOne = ArkLevelType.ACTIVITIES.display,
        catTwo = "",
        catThree = "DP-1",
    )
    private val holder = ArkGameDataHolder(
        stageMap = mapOf(
            "act1dp_01" to ArkStage(levelId = activity.levelId!!, zoneId = "act1dp_zone1", stageId = "act1dp_01", code = "DP-1"),
        ),
        zoneMap = emptyMap(),
        zoneActivityMap = mapOf("act1dp_zone1" to ArkActivity(id = "act1dp", name = "登临意")),
        arkCharacterMap = emptyMap(),
        arkTowerMap = emptyMap(),
        arkCrisisV2InfoMap = emptyMap(),
    )

    @Test
    fun repairFillsOnlyBlankActivityNamesAndIsIdempotent() = runTest {
        val row = repository.insertEntity(activity.copy())
        val fallback = repository.insertEntity(activity.copy(catTwo = null, catThree = null))
        val mainline = repository.insertEntity(activity.copy(catOne = ArkLevelType.MAINLINE.display, catTwo = null))

        assertEquals(LevelNameRepairStat(2, 2, 0, 0), service.repairMissingActivityNames(holder))
        assertEquals("登临意", repository.findById(row.id)!!.catTwo)
        assertEquals("登临意", repository.findById(fallback.id)!!.catTwo)
        assertNull(repository.findById(mainline.id)!!.catTwo)
        assertEquals(LevelNameRepairStat(0, 0, 0, 0), service.repairMissingActivityNames(holder))
        verify(exactly = 1) { eventPublisher.publishEvent(ArkLevelsSyncedEvent) }
    }

    @Test
    fun malformedAndUnknownRowsStayPendingWithoutBlockingRepair() = runTest {
        val broken = repository.insertEntity(activity.copy(stageId = null, catThree = null))
        val unknown = repository.insertEntity(activity.copy(levelId = "activities/act38rune/level_act38rune_01", stageId = "act38rune_01"))
        val healthy = repository.insertEntity(activity.copy())

        assertEquals(LevelNameRepairStat(3, 1, 0, 2), service.repairMissingActivityNames(holder))
        assertEquals("", repository.findById(broken.id)!!.catTwo)
        assertEquals("", repository.findById(unknown.id)!!.catTwo)
        assertEquals("登临意", repository.findById(healthy.id)!!.catTwo)
    }

    @Test
    fun concurrentRepairsCountAsSkippedAndDoNotPublishEvents() = runTest {
        val raced = mockk<ArkLevelRepository> {
            every { findAllBlankCatTwoByCatOne(any()) } returns listOf(activity.copy(id = 7))
            every { updateCatTwoByIds(listOf(7L to "登临意")) } returns 0
        }
        assertEquals(LevelNameRepairStat(1, 0, 1, 0), serviceWith(raced).repairMissingActivityNames(holder))
        verify(exactly = 0) { eventPublisher.publishEvent(ArkLevelsSyncedEvent) }
    }

    @Test
    fun startupRepairRunsOncePerThrottleWindow() = runTest {
        val repo = mockk<ArkLevelRepository> {
            every { countBlankCatTwoByCatOne(any()) } returns 0
        }
        every { redisCache.setCacheStringIfAbsent("level:name-repair:last-run", any(), 24.hours) } returnsMany listOf(true, false, true)
        val service = serviceWith(repo)

        for (calls in listOf(1, 1, 2)) {
            service.repairMissingActivityNames(LevelNameRepairSource.STARTUP)
            verify(exactly = calls) { repo.countBlankCatTwoByCatOne(ArkLevelType.ACTIVITIES.display) }
        }
    }

    @Test
    fun startupRepairProceedsWhenRedisFails() = runTest {
        val repo = mockk<ArkLevelRepository> {
            every { countBlankCatTwoByCatOne(any()) } returns 0
        }
        every { redisCache.setCacheStringIfAbsent(any(), any(), any()) } throws IllegalStateException("offline")
        val proceeding = serviceWith(repo)

        val stat = proceeding.repairMissingActivityNames(LevelNameRepairSource.STARTUP)

        assertEquals(0, stat.scanned)
        verify(exactly = 1) { repo.countBlankCatTwoByCatOne(ArkLevelType.ACTIVITIES.display) }
    }

    private fun serviceWith(repository: ArkLevelRepository): ArkLevelService = ArkLevelService(
        properties = MaaCopilotProperties(),
        githubRepo = mockk(),
        redisCache = redisCache,
        arkLevelRepo = repository,
        arkLevelEntityConverter = ArkLevelEntityConverter(),
        eventPublisher = eventPublisher,
    )
}
