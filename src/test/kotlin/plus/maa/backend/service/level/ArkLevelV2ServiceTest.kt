package plus.maa.backend.service.level

import com.github.benmanes.caffeine.cache.Cache
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.test.util.ReflectionTestUtils
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.ktorm.ArkLevelRepository
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS

class ArkLevelV2ServiceTest : TestDbSupport() {
    private val repository = ArkLevelRepository(jdbi)
    private val service = ArkLevelV2Service(repository)

    private fun insert(
        levelId: String? = "activities/act1dp/level_act1dp_01",
        stageId: String? = "act1dp_01",
        catOne: String? = ArkLevelType.ACTIVITIES.display,
        catTwo: String? = "登临意",
        catThree: String? = "DP-1",
        name: String? = "登临意",
        width: Int = 9,
        height: Int = 6,
        isOpen: Boolean? = null,
        closeTime: LocalDateTime? = null,
        updatedAt: LocalDateTime? = LocalDateTime.now(),
    ): ArkLevelEntity = repository.insertEntity(
        ArkLevelEntity(
            levelId = levelId, stageId = stageId, sha = "sha-$stageId",
            catOne = catOne, catTwo = catTwo, catThree = catThree, name = name,
            width = width, height = height, isOpen = isOpen, closeTime = closeTime, updatedAt = updatedAt,
        ),
    )

    private fun versionOf(lite: Boolean = false) = ArkLevelV2Service(repository).snapshot(lite).version

    @Test
    fun withSizeIsAProjectionOfTheSharedSnapshot() {
        insert()
        insert(levelId = "activities/act1dp/level_act1dp_02", stageId = "act1dp_02")

        val snapshot = service.snapshot(lite = false)
        val noSize = snapshot.toPayload(withSize = false)
        val sized = snapshot.toPayload(withSize = true)

        assertEquals(snapshot.version, noSize.version)
        assertEquals(snapshot.version, sized.version)
        assertEquals(noSize.levels.size, sized.levels.size)
    }

    @Test
    fun liteVersionIsIndependentFromFull() {
        insert(updatedAt = LocalDateTime.now().minusMonths(6))

        assertNotEquals(versionOf(lite = false), versionOf(lite = true))
        assertEquals(1, service.snapshot(lite = false).toPayload(withSize = false).levels.size)
        assertEquals(0, service.snapshot(lite = true).toPayload(withSize = false).levels.size)
    }

    @Test
    fun versionIsStableAcrossCallsWhenNothingChanges() {
        insert()
        insert(stageId = "act1dp_02", levelId = "activities/act1dp/level_act1dp_02")

        assertEquals(versionOf(), versionOf())
    }

    @Test
    fun versionChangesWhenRowContentChanges() {
        val row = insert()
        val before = versionOf()

        repository.saveAll(listOf(repository.findById(row.id)!!.apply { name = "改过的名字" }))

        assertNotEquals(before, versionOf(), "字段变化必须改变版本号（否则客户端永远拿旧值）")
    }

    @Test
    fun versionIgnoresFieldsAbsentFromTheResponse() {
        // 开放状态不出现在响应中，不应让每日状态更新触发客户端重新下载。
        val row = insert(isOpen = true)
        val before = versionOf()

        repository.saveAll(listOf(repository.findById(row.id)!!.apply { isOpen = false }))

        assertEquals(before, versionOf(), "is_open 不进响应，不得改变版本号")

        val afterOpen = versionOf()
        repository.saveAll(
            listOf(repository.findById(row.id)!!.apply { closeTime = LocalDateTime.of(2026, 1, 1, 0, 0, 0) }),
        )

        assertEquals(afterOpen, versionOf(), "close_time 不进响应，不得改变版本号")
    }

    @Test
    fun digestCoversEveryFieldTheResponseCarries() {
        val row = insert(catTwo = "旧活动", catThree = "OLD-1", name = "旧关卡名", width = 9, height = 6)

        val mutations: List<Pair<String, (ArkLevelEntity) -> Unit>> = listOf(
            "level_id" to { it.levelId = "activities/act1dp/level_act1dp_changed" },
            "stage_id" to { it.stageId = "act1dp_99" },
            "cat_one" to { it.catOne = "主题曲" },
            "cat_two" to { it.catTwo = "新活动" },
            "cat_three" to { it.catThree = "NEW-1" },
            "name" to { it.name = "新关卡名" },
            "width" to { it.width = 20 },
            "height" to { it.height = 30 },
        )

        mutations.forEach { (field, mutate) ->
            val before = versionOf()
            repository.saveAll(listOf(repository.findById(row.id)!!.apply(mutate)))
            assertNotEquals(before, versionOf(), "$field 出现在响应里，其变化必须改变版本号")
        }
    }

    @Test
    fun versionIgnoresUpdatedAtChanges() {
        val row = insert()
        val before = versionOf()

        repository.updateUpdatedAtByIds(listOf(row.id to LocalDateTime.of(2030, 1, 1, 0, 0, 0)))

        assertEquals(before, versionOf(), "updated_at 不进入摘要")
    }

    @Test
    fun versionDistinguishesFieldBoundaries() {
        // 没有分隔符时，("ab", "c") 与 ("a", "bc") 的摘要输入相同。
        insert(levelId = "ab", stageId = "c")
        val before = versionOf()

        repository.deleteById(repository.findAllOrdered().single().id)
        insert(levelId = "a", stageId = "bc")

        assertNotEquals(before, versionOf(), "字段拼接必须可无歧义还原")
    }

    @Test
    fun emptyTableHasWellFormedVersion() {
        val snapshot = service.snapshot(lite = false)

        assertEquals(32, snapshot.version.length)
        assertEquals(Regex("^[0-9a-f]{32}$").matches(snapshot.version), true)
        assertEquals(emptyList<Any>(), snapshot.rows)
    }

    @Test
    fun liteIncludesAllRecentlySyncedTypes() {
        // 服务查询时重新计算窗口起点，测试数据在边界两侧各留一分钟余量。
        val start = ArkLevelV2Service.liteWindowStart()
        val recent = insert(levelId = "act-new", stageId = "act_new", updatedAt = LocalDateTime.now().minusDays(1))
        val nearBoundary = insert(levelId = "act-edge", stageId = "act_edge", updatedAt = start.plusMinutes(1))
        val mainNew = insert(levelId = "main-new", stageId = "main_new", catOne = "主题曲", updatedAt = LocalDateTime.now())
        val legionNew = insert(levelId = "legion-new", stageId = "legion_new", catOne = "保全派驻", updatedAt = LocalDateTime.now())
        insert(levelId = "act-old", stageId = "act_old", updatedAt = start.minusMinutes(1))
        insert(levelId = "act-null", stageId = "act_null", updatedAt = null)

        val lite = service.snapshot(lite = true).toPayload(withSize = false).levels
        assertEquals(
            setOf(recent.levelId, nearBoundary.levelId, mainNew.levelId, legionNew.levelId),
            lite.map { it.levelId }.toSet(),
        )
        assertEquals(6, service.snapshot(lite = false).toPayload(withSize = false).levels.size, "full 变体不受窗口影响")
    }

    @Test
    fun snapshotsExpireHourlyEvenWithoutSyncEvents() {
        val cache = ReflectionTestUtils.getField(service, "snapshots") as Cache<*, *>
        assertEquals(Duration.ofHours(1), cache.policy().expireAfterWrite().orElseThrow().expiresAfter)
    }

    @Test
    fun syncEventEvictsStaleSnapshotAndRewarmsBothVariants() {
        insert(levelId = "act-1", stageId = "act_1")
        val staleFull = service.snapshot(lite = false)

        service.snapshot(lite = true)
        insert(levelId = "act-2", stageId = "act_2")
        assertSame(staleFull, service.snapshot(lite = false))

        service.onArkLevelsChanged(ArkLevelsSyncedEvent)
        insert(levelId = "act-3", stageId = "act_3")

        val warmedFull = service.snapshot(lite = false)
        val warmedLite = service.snapshot(lite = true)
        assertEquals(2, warmedFull.rows.size, "full 快照须按当前库重算")
        assertEquals(2, warmedLite.rows.size, "lite 快照同须重算（两行 updated_at 均在窗口内）")
        assertNotEquals(staleFull.version, warmedFull.version)
        assertEquals(warmedFull.version, warmedLite.version)
    }

    @Test
    fun inFlightLoadCannotOverwriteWarmedSnapshot() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val repo = mockk<ArkLevelRepository>()
        every { repo.findAllOrdered() } answers {
            started.countDown()
            check(release.await(5, SECONDS))
            emptyList()
        } andThen listOf(ArkLevelEntity(name = "new"))
        every { repo.findAllUpdatedSince(any()) } returns emptyList()
        val levels = ArkLevelV2Service(repo)
        val old = CompletableFuture.supplyAsync { levels.snapshot(lite = false) }
        try {
            assertTrue(started.await(5, SECONDS))
            levels.onArkLevelsChanged(ArkLevelsSyncedEvent)
        } finally {
            release.countDown()
        }
        assertTrue(old.get(5, SECONDS).rows.isEmpty())
        assertEquals("new", levels.snapshot(lite = false).rows.single().name)
    }

    @Test
    fun rowsAreOrderedByStageIdThenId() {
        insert(levelId = "b", stageId = "st-2")
        insert(levelId = "a", stageId = "st-1")
        insert(levelId = "c", stageId = "st-2")

        assertEquals(listOf("st-1", "st-2", "st-2"), service.snapshot(lite = false).toPayload(withSize = false).levels.map { it.stageId })
    }

    @Test
    fun noSizeVariantDropsWidthHeight() {
        insert(width = 12, height = 8)

        val row = service.snapshot(lite = false).toPayload(withSize = false).levels.single()
        assertNull(row.width)
        assertNull(row.height)

        val sized = service.snapshot(lite = false).toPayload(withSize = true).levels.single()
        assertEquals(12, sized.width)
        assertEquals(8, sized.height)
    }

    @Test
    fun nullableColumnsDegradeToEmptyStringLikeV1() {
        val row = insert(levelId = "act-1", catTwo = null, catThree = null, name = null)

        val dto = service.snapshot(lite = false).toPayload(withSize = false).levels.single()
        assertEquals("", dto.catTwo)
        assertEquals("", dto.catThree)
        assertEquals("", dto.name)
        assertEquals("act-1", dto.levelId)
        assertEquals(row.stageId, dto.stageId)
    }

    @Test
    fun versionTreatsNullAndEmptyStringAsTheSameContent() {
        // NULL 和空串映射为相同的响应值，版本号也应相同。
        val a = insert(levelId = "act-1", catTwo = null, stageId = "st-1")
        val v1 = versionOf()
        repository.saveAll(listOf(repository.findById(a.id)!!.apply { catTwo = "" }))

        assertEquals(v1, versionOf(), "NULL 与空串对响应内容等价，不必让全量客户端重下")
    }
}
