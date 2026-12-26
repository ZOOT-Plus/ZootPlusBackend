package plus.maa.backend.service.level

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.repository.ArkLevelRepository
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.ArkLevelEntity
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS

class ArkLevelV2ServiceTest : TestDbSupport() {
    private val repository = ArkLevelRepository(jdbi)
    private val service = ArkLevelV2Service(repository)

    private val level = ArkLevelEntity(
        levelId = "activities/act1dp/level_act1dp_01",
        stageId = "act1dp_01",
        catOne = ArkLevelType.ACTIVITIES.display,
        catTwo = "登临意",
        catThree = "DP-1",
        name = "关卡",
        width = 9,
        height = 6,
    )

    private fun version() = ArkLevelV2Service(repository).snapshot(lite = false).version

    @Test
    fun versionTracksOnlyResponseFields() {
        val row = repository.insertEntity(level)
        val before = version()
        val changes = mapOf(
            "level_id" to row.copy(levelId = "changed"),
            "stage_id" to row.copy(stageId = "changed"),
            "cat_one" to row.copy(catOne = "主题曲"),
            "cat_two" to row.copy(catTwo = "新活动"),
            "cat_three" to row.copy(catThree = "NEW-1"),
            "name" to row.copy(name = "新关卡名"),
            "width" to row.copy(width = 20),
            "height" to row.copy(height = 30),
        )
        for ((field, edited) in changes) {
            repository.save(edited)
            assertNotEquals(before, version(), field)
        }

        repository.save(row.copy(isOpen = false, closeTime = LocalDateTime.now()))
        assertEquals(before, version())
    }

    @Test
    fun equivalentNullAndEmptyTextAndTimestampBackfillKeepTheSameVersion() {
        val row = repository.insertEntity(level.copy(catTwo = null, name = null, updatedAt = null))
        val snapshot = service.snapshot(lite = false)
        assertEquals("094e1d6632eabb6aae6a50522dbce87c", snapshot.version)
        val dto = snapshot.toPayload(withSize = false).levels.single()
        assertEquals("", dto.catTwo)
        assertEquals("", dto.name)
        repository.save(row.copy(catTwo = "", name = ""))
        assertEquals(1, repository.updateUpdatedAtByIds(listOf(row.id to LocalDateTime.now())))
        assertEquals(snapshot.version, version())
    }

    @Test
    fun versionDistinguishesFieldBoundaries() {
        val row = repository.insertEntity(level.copy(levelId = "ab", stageId = "c"))
        val before = version()
        repository.save(row.copy(levelId = "a", stageId = "bc"))
        assertNotEquals(before, version())
    }

    @Test
    fun emptyTableHasWellFormedVersion() {
        val snapshot = service.snapshot(lite = false)
        assertTrue(snapshot.version.matches(Regex("[0-9a-f]{32}")))
        assertTrue(snapshot.rows.isEmpty())
    }

    @Test
    fun onlyLiteExcludesRowsOlderThanThreeMonthsOrWithoutASyncTime() {
        val start = LocalDateTime.now().minusMonths(3)
        repository.insertEntity(level.copy(stageId = "old", updatedAt = start.minusDays(1)))
        repository.insertEntity(level.copy(stageId = "pending", updatedAt = null))
        repository.insertEntity(level.copy(stageId = "recent", updatedAt = start.plusDays(1)))
        repository.insertEntity(level.copy(stageId = "main", catOne = "主题曲"))

        val full = service.snapshot(lite = false)
        val lite = service.snapshot(lite = true)
        assertEquals(4, full.rows.size)
        assertEquals(listOf("main", "recent"), lite.rows.map { it.stageId })
        assertNotEquals(full.version, lite.version)
    }

    @Test
    fun syncEvictsStaleSnapshotAndRewarmsBothVariants() {
        repository.insertEntity(level.copy(stageId = "act_1"))
        val staleFull = service.snapshot(lite = false)

        service.snapshot(lite = true)
        repository.insertEntity(level.copy(stageId = "act_2"))
        assertSame(staleFull, service.snapshot(lite = false))

        service.onArkLevelsChanged()
        repository.insertEntity(level.copy(stageId = "act_3"))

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
            levels.onArkLevelsChanged()
        } finally {
            release.countDown()
        }
        assertTrue(old.get(5, SECONDS).rows.isEmpty())
        assertEquals("new", levels.snapshot(lite = false).rows.single().name)
    }
}
