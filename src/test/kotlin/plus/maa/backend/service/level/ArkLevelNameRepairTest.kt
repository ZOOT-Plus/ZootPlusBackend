package plus.maa.backend.service.level

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.GithubRepository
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
    private val service = ArkLevelService(
        properties = MaaCopilotProperties(),
        githubRepo = mockk<GithubRepository>(relaxed = true),
        redisCache = redisCache,
        arkLevelRepo = repository,
        arkLevelEntityConverter = ArkLevelEntityConverter(),
        eventPublisher = eventPublisher,
    )

    /** 桩快照：activities/act1dp/level_act1dp_01 → act1dp_zone1 → [activityName]。 */
    private fun holder(activityName: String = "登临意"): ArkGameDataHolder = ArkGameDataHolder(
        stageMap = mapOf(
            "act1dp_01" to ArkStage(
                levelId = "activities/act1dp/level_act1dp_01",
                zoneId = "act1dp_zone1",
                stageId = "act1dp_01",
                code = "DP-1",
            ),
        ),
        zoneMap = emptyMap(),
        zoneActivityMap = mapOf("act1dp_zone1" to ArkActivity(id = "act1dp", name = activityName)),
        arkCharacterMap = emptyMap(),
        arkTowerMap = emptyMap(),
        arkCrisisV2InfoMap = emptyMap(),
    )

    private fun emptyHolder(): ArkGameDataHolder = ArkGameDataHolder(
        stageMap = emptyMap(),
        zoneMap = emptyMap(),
        zoneActivityMap = emptyMap(),
        arkCharacterMap = emptyMap(),
        arkTowerMap = emptyMap(),
        arkCrisisV2InfoMap = emptyMap(),
    )

    private fun insertLevel(
        levelId: String? = "activities/act1dp/level_act1dp_01",
        stageId: String? = "act1dp_01",
        catOne: String? = ArkLevelType.ACTIVITIES.display,
        catTwo: String? = "",
        catThree: String? = "DP-1",
    ): ArkLevelEntity = repository.insertEntity(
        ArkLevelEntity(
            levelId = levelId,
            stageId = stageId,
            sha = "sha-1",
            catOne = catOne,
            catTwo = catTwo,
            catThree = catThree,
            name = "关卡名",
            width = 9,
            height = 6,
        ),
    )

    @Test
    fun repairFillsBlankActivityName() = runTest {
        val row = insertLevel()

        val stat = service.repairMissingActivityNames(holder())

        assertEquals(1, stat.scanned)
        assertEquals(1, stat.repaired)
        assertEquals(0, stat.skipped)
        assertEquals(0, stat.stillEmpty)
        assertEquals("登临意", repository.findById(row.id)!!.catTwo)
        verify(exactly = 1) { eventPublisher.publishEvent(ArkLevelsSyncedEvent) }
    }

    @Test
    fun repairIsIdempotent() = runTest {
        insertLevel()

        val first = service.repairMissingActivityNames(holder())
        val second = service.repairMissingActivityNames(holder())

        assertEquals(1, first.repaired)
        assertEquals(0, second.repaired, "重复执行第二次应为 0 变更")
        assertEquals(0, second.scanned, "已修复的行不再命中空值查询")
        assertEquals(1, repository.count(), "回填不新增行")
        verify(exactly = 1) { eventPublisher.publishEvent(ArkLevelsSyncedEvent) }
    }

    @Test
    fun repairKeepsUnresolvableRowBlank() = runTest {
        val row = insertLevel(levelId = "activities/act38rune/level_act38rune_01", stageId = "act38rune_01", catThree = "R-1")

        val stat = service.repairMissingActivityNames(emptyHolder())

        assertEquals(1, stat.scanned)
        assertEquals(0, stat.repaired)
        assertEquals(1, stat.stillEmpty)
        assertEquals("", repository.findById(row.id)!!.catTwo)
    }

    @Test
    fun repairIgnoresNonActivityCategories() = runTest {
        // 其他类型的解析器可能改写 cat_three，无法据此还原地图编号。
        val mainline = insertLevel(
            levelId = "obt/main/level_main_01-07",
            stageId = "main_01-07",
            catOne = ArkLevelType.MAINLINE.display,
            catTwo = null,
            catThree = "1-7",
        )
        val legion = insertLevel(
            levelId = "obt/legion/lt06/level_lt06_01",
            stageId = "lt06_01",
            catOne = ArkLevelType.LEGION.display,
            catTwo = null,
            catThree = "LT-1",
        )

        val stat = service.repairMissingActivityNames(holder())

        assertEquals(0, stat.scanned)
        assertEquals(0, stat.repaired)
        assertEquals(null, repository.findById(mainline.id)!!.catTwo)
        assertEquals(null, repository.findById(legion.id)!!.catTwo)
    }

    @Test
    fun repairFallsBackToStageIdWhenCatThreeIsNull() = runTest {
        val row = insertLevel(catThree = null)

        service.repairMissingActivityNames(holder())

        assertEquals("登临意", repository.findById(row.id)!!.catTwo)
    }

    @Test
    fun repairContinuesAfterMalformedRow() = runTest {
        val broken = insertLevel(stageId = null, catThree = null)
        val healthy = insertLevel()

        val stat = service.repairMissingActivityNames(holder())

        assertEquals(2, stat.scanned)
        assertEquals(1, stat.repaired)
        assertEquals(1, stat.stillEmpty)
        assertEquals("", repository.findById(broken.id)!!.catTwo)
        assertEquals("登临意", repository.findById(healthy.id)!!.catTwo)
    }

    @Test
    fun repairCountsLostRaceAsSkipped() = runTest {
        // 模拟读到空名后被另一任务抢先填好，条件更新应计为 skipped。
        val racedRepository = mockk<ArkLevelRepository> {
            every { findAllBlankCatTwoByCatOne(any()) } returns listOf(
                ArkLevelEntity(
                    id = 7,
                    levelId = "activities/act1dp/level_act1dp_01",
                    stageId = "act1dp_01",
                    catOne = ArkLevelType.ACTIVITIES.display,
                    catTwo = "",
                    catThree = "DP-1",
                ),
            )
            every { updateCatTwoByIds(listOf(7L to "登临意")) } returns 0
        }
        val racedService = ArkLevelService(
            properties = MaaCopilotProperties(),
            githubRepo = mockk<GithubRepository>(relaxed = true),
            redisCache = mockk<RedisCache>(relaxed = true),
            arkLevelRepo = racedRepository,
            arkLevelEntityConverter = ArkLevelEntityConverter(),
            eventPublisher = eventPublisher,
        )

        val stat = racedService.repairMissingActivityNames(holder())

        assertEquals(1, stat.scanned)
        assertEquals(0, stat.repaired)
        assertEquals(1, stat.skipped, "实际影响 0 行 = 竞争失败，值已被他人填好")
        assertEquals(0, stat.stillEmpty)
    }

    @Test
    fun gateStopsBeforeSnapshotWhenNoActivityRowIsBlank() = runTest {
        val mainline = insertLevel(
            levelId = "obt/main/level_main_01-07",
            stageId = "main_01-07",
            catOne = ArkLevelType.MAINLINE.display,
            catTwo = null,
            catThree = "1-7",
        )

        val stat = service.repairMissingActivityNames(LevelNameRepairSource.STARTUP)

        assertEquals(0, stat.scanned)
        assertEquals(0, stat.repaired)
        assertEquals(0, stat.stillEmpty)
        assertEquals(null, repository.findById(mainline.id)!!.catTwo)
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
        githubRepo = mockk<GithubRepository>(relaxed = true),
        redisCache = redisCache,
        arkLevelRepo = repository,
        arkLevelEntityConverter = ArkLevelEntityConverter(),
        eventPublisher = eventPublisher,
    )
}
