package plus.maa.backend.repository

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.repository.entity.ArkLevelEntity
import java.time.LocalDateTime

class ArkLevelRepositoryTest : TestDbSupport() {
    private val repository = ArkLevelRepository(jdbi)

    private val time = LocalDateTime.of(2025, 1, 1, 12, 0)
    private val level = ArkLevelEntity(
        levelId = "lv-a", stageId = "st-a", sha = "sha-a",
        catOne = "活动关卡", catTwo = "登临意", catThree = "DP-1", name = "关卡A",
        width = 9, height = 6, isOpen = true, closeTime = time.plusDays(3), updatedAt = time,
    )

    @Test
    fun lookupByStageOrLevelIncludesAllMatchingVariants() {
        val a = repository.insertEntity(level.copy())
        val variant = repository.insertEntity(level.copy(levelId = "lv-b", sha = "sha-b", isOpen = false))
        val other = repository.insertEntity(ArkLevelEntity(stageId = "st-c", sha = "sha-c", updatedAt = null))
        assertEquals(a, repository.findByLevelId("lv-a"))
        assertNull(repository.findByLevelId("missing"))
        assertEquals(other, repository.findByStageId("st-c"))
        assertNull(repository.findByStageId("missing"))
        assertEquals(setOf(a, variant), repository.findAllByStageIds(listOf("st-a", "missing")).toSet())
        assertTrue(repository.findAllByStageIds(emptyList()).isEmpty())
        assertEquals(listOf(a), repository.findAllOpenLevels())
        assertEquals(setOf("sha-a", "sha-b", "sha-c"), repository.findAllShaBy().map { it.sha }.toSet())
    }

    @Test
    fun fuzzyLevelIdIsCaseSensitiveAndAllowsLikeWildcards() {
        val normal = repository.insertEntity(level.copy(levelId = "main_1-7"))
        val variant = repository.insertEntity(level.copy(levelId = "hard_1x7"))
        assertEquals(listOf(normal), repository.findByLevelIdFuzzy("1-7"))
        assertEquals(setOf(normal, variant), repository.findByLevelIdFuzzy("1_7").toSet())
        assertEquals(listOf(variant), repository.findByLevelIdFuzzy("hard%7"))
        assertTrue(repository.findByLevelIdFuzzy("MAIN").isEmpty())
    }

    @Test
    fun keywordMatchesNameLevelOrStageWithoutDuplicatingRows() {
        repository.insertEntity(level.copy())
        val match = repository.insertEntity(level.copy(name = "关卡B", levelId = "lv-b", stageId = "st-b"))
        for (keyword in listOf("关卡B", "lv-b", "st-b", "-b")) {
            assertEquals(listOf(match), repository.queryLevelByKeyword(keyword))
        }
    }

    @Test
    fun openStatusRefreshPreservesConcurrentBackfillsAndSkipsDeletedOrUnchangedRows() {
        val pending = repository.insertEntity(level.copy(catTwo = null, updatedAt = null, isOpen = null, closeTime = null))
        repository.insertEntity(level.copy(catOne = "主题曲"))
        val removed = repository.insertEntity(level.copy(levelId = "lv-b"))
        val rows = repository.findOpenStatusPage("活动关卡", afterId = null, limit = 2)
        assertEquals(listOf(pending.id, removed.id), rows.map { it.id })

        repository.updateCatTwoByIds(listOf(pending.id to "活动名"))
        repository.updateUpdatedAtByIds(listOf(pending.id to time))
        repository.deleteById(removed.id)

        // close_time 只保留毫秒，重试不应因亚毫秒差异重写。
        val updates = rows.map { it.copy(isOpen = false, closeTime = time.plusNanos(100_000)) }
        assertEquals(1, repository.updateOpenStatus(updates))
        assertEquals(0, repository.updateOpenStatus(updates))
        val expected = pending.copy(catTwo = "活动名", updatedAt = time, isOpen = false, closeTime = time)
        assertEquals(expected, repository.findById(pending.id))
        assertNull(repository.findById(removed.id))
    }

    @Test
    fun mixedUpsertBackfillsIdsAndDoesNotRefreshExistingSyncTimes() {
        val explicit = repository.save(level.copy(id = 42))
        val pending = repository.save(level.copy(levelId = "old", updatedAt = null))
        assertEquals(1L, pending.id)

        val edited = explicit.copy(name = "edited", isOpen = false, closeTime = null, updatedAt = time.plusDays(1))
        val fresh = level.copy(levelId = "new", updatedAt = time.plusDays(2))
        repository.saveAll(listOf(edited, fresh, pending.copy(isOpen = false, updatedAt = time)))

        assertEquals(3L, repository.count())
        assertEquals(edited.copy(updatedAt = time), repository.findById(42L))
        assertEquals(pending.copy(isOpen = false), repository.findById(pending.id))
        assertTrue(fresh.id > 0)
        assertEquals(fresh, repository.findById(fresh.id))
    }

    @Test
    fun activityRepairOnlyWritesStillBlankNames() {
        val missing = repository.insertEntity(level.copy(catTwo = null))
        val empty = repository.insertEntity(level.copy(catTwo = ""))
        val named = repository.insertEntity(level.copy())
        repository.insertEntity(level.copy(catOne = "主题曲", catTwo = null))

        assertEquals(2L, repository.countBlankCatTwoByCatOne("活动关卡"))
        assertEquals(listOf(missing, empty), repository.findAllBlankCatTwoByCatOne("活动关卡"))
        val updates = listOf(missing.id to "活动A", empty.id to "活动B", named.id to "覆盖", 999L to "不存在")
        assertEquals(2, repository.updateCatTwoByIds(updates))
        assertEquals(0, repository.updateCatTwoByIds(emptyList()))
        assertEquals(missing.copy(catTwo = "活动A"), repository.findById(missing.id))
        assertEquals(empty.copy(catTwo = "活动B"), repository.findById(empty.id))
        assertEquals(named, repository.findById(named.id))
    }

    @Test
    fun legacyRowsHaveNoDefaultSyncTimeAndBackfillNeverOverwritesASync() {
        jdbi.useHandle<Exception> { it.execute("INSERT INTO ark_level (level_id, sha, width, height) VALUES ('legacy', 'sha', 1, 1)") }
        val synced = repository.insertEntity(level.copy())
        assertEquals(1L, repository.countNullUpdatedAt())
        val legacy = repository.findAllNullUpdatedAt().single()
        assertEquals("legacy", legacy.levelId)
        val backfill = time.minusDays(1)
        assertEquals(1, repository.updateUpdatedAtByIds(listOf(legacy.id to backfill, synced.id to backfill)))
        assertEquals(0, repository.updateUpdatedAtByIds(emptyList()))
        assertEquals(backfill, repository.findById(legacy.id)!!.updatedAt)
        assertEquals(time, repository.findById(synced.id)!!.updatedAt)
        assertEquals(0L, repository.countNullUpdatedAt())
    }

    @Test
    fun liteIncludesTheBoundaryAcrossCategoriesInTheSameOrderAsFull() {
        val later = repository.insertEntity(level.copy(stageId = "b", updatedAt = time.plusDays(1)))
        val old = repository.insertEntity(level.copy(stageId = "a", updatedAt = time.minusDays(1)))
        val edge = repository.insertEntity(level.copy(stageId = "a", catOne = "主题曲"))
        val pending = repository.insertEntity(level.copy(stageId = "b", updatedAt = null))

        assertEquals(listOf(old, edge, later, pending), repository.findAllOrdered())
        assertEquals(listOf(edge, later), repository.findAllUpdatedSince(time))
    }

    @Test
    fun sixStarLabelMigrationOnlyTouchesMislabeledSixStarStages() {
        val mainline = level.copy(catOne = "主题曲", stageId = "main_15-05", catThree = "15-6（标准）")
        val normal = repository.insertEntity(mainline.copy())
        val sixStar = repository.insertEntity(mainline.copy(stageId = "main_15-05#s"))
        val activity = repository.insertEntity(level.copy(stageId = "act1_01#s", catThree = "DP-1（标准）"))
        val sql = requireNotNull(javaClass.classLoader.getResource("db/migration/V5__fix_six_star_level_label.sql")).readText()

        for (updated in listOf(1, 0)) {
            assertEquals(updated, jdbi.withHandle<Int, Exception> { it.createUpdate(sql).execute() })
            assertEquals(sixStar.copy(catThree = "15-6（险地）"), repository.findById(sixStar.id))
        }
        assertEquals(normal, repository.findById(normal.id))
        assertEquals(activity, repository.findById(activity.id))
    }
}
