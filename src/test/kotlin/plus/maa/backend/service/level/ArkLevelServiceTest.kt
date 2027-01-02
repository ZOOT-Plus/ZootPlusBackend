package plus.maa.backend.service.level

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import io.valkey.params.SetParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.controller.request.copilot.PrtsCUDRequest
import plus.maa.backend.repository.ArkLevelRepository
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.entity.github.GithubCommit
import plus.maa.backend.repository.entity.github.GithubContent
import plus.maa.backend.repository.entity.github.GithubTree
import plus.maa.backend.repository.entity.github.GithubTrees
import plus.maa.backend.service.CopilotService
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ArkLevelServiceTest : TestDbSupport() {
    private val levels = ArkLevelRepository(jdbi)
    private val github = mockk<GithubRepository>()
    private val v2 = mockk<ArkLevelV2Service>(relaxed = true)
    private val stored = mutableMapOf<String, String>()
    private val cache = RedisCache(
        60,
        mockk {
            every { this@mockk.get(any()) } answers { stored[firstArg()] }
            every { set(any(), any(), SetParams()) } answers {
                stored[firstArg()] = secondArg()
                "OK"
            }
        },
    )
    private val service = serviceWith(levels)

    private fun serviceWith(repository: ArkLevelRepository) = ArkLevelService(
        MaaCopilotProperties(),
        github,
        cache,
        repository,
        ArkLevelEntityConverter(),
        Dispatchers.IO,
        v2::onArkLevelsChanged,
    )

    private val files = github.stubGameFiles()

    private fun stubTileTree(vararg tiles: GithubTree) {
        fun tree(sha: String, path: String, next: String) = GithubTrees(sha, "", listOf(GithubTree(path, "", "tree", next, null)))

        coEvery { github.getTrees(any(), "root") } returns tree("root", "resource", "dir")
        coEvery { github.getTrees(any(), "dir") } returns tree("dir", "Arknights-Tile-Pos", "tiles")
        coEvery { github.getTrees(any(), "tiles") } returns GithubTrees("tiles", "", tiles.toList())
    }

    private fun prepareSync(vararg extra: GithubTree) {
        coEvery { github.getCommits(any()) } returns listOf(GithubCommit("root"))
        stubTileTree(GithubTree("camp.json", "", "blob", "new-sha", null), *extra)
        files["camp.json"] = """{"levelId":"obt/campaign/level_camp_02","stageId":"camp_02","code":"炎国","name":"龙门外环"}"""
    }

    @Test
    fun uploadPrefersAnExactTrainingLevelIdOverALongerPrefixMatch() {
        plus.maa.backend.repository.UserRepository(jdbi).insertEntity(
            plus.maa.backend.repository.entity.UserEntity(
                userId = 7,
                email = "author@example.org",
                activated = true,
                pwdUpdateTime = java.time.Instant.EPOCH,
            ),
        )
        for (i in listOf(10, 1)) {
            levels.insertEntity(
                ArkLevelEntity(
                    levelId = "obt/training/level_training_$i",
                    stageId = "tr_" + i.toString().padStart(2, '0'),
                    sha = "sha-$i",
                    catOne = "训练关卡",
                ),
            )
        }
        val repo = CopilotRepository(jdbi)
        val writer = CopilotService(
            repo, mockk(relaxed = true), httpJson, service, cache, mockk(relaxed = true),
            LocalCaches(), mockk(relaxed = true), MaaCopilotProperties(), mockk(relaxed = true),
            mockk(relaxed = true), Runnable::run,
        )
        val content = """{"stage_name":"obt/training/level_training_1","minimum_required":"v4.0.0","opers":[],"actions":[]}"""
        val id = writer.upload(7, PrtsCUDRequest(content))
        assertEquals("tr_01", repo.findById(id)!!.stageName)
    }

    @Test
    fun retriesActivityTrainingMapsWhenOnlyTheZoneIsAvailable() = runTest {
        val tutorial = "tr_26-obt-training-level_training_26.json"
        prepareSync(GithubTree(tutorial, "", "blob", "tutorial-sha", null))
        files[tutorial] = """{"levelId":"obt/training/level_training_26","stageId":"tr_26","code":"TR-26","name":"内在威胁"}"""
        files["stage_table.json"] = """
            {"stages":{"tr_26":{"levelId":"Obt/Training/level_training_26","stageId":"tr_26","zoneId":"act2mainss_zone1","code":"TR-26"}}}
        """.trimIndent()
        files["zone_table.json"] = """
            {"zones":{"act2mainss_zone1":{"zoneID":"act2mainss_zone1","zoneNameFirst":"Dissociative Recombination","zoneNameSecond":"离解复合"}}}
        """.trimIndent()
        files["activity_table.json"] = """{"zoneToActivity":{},"basicInfo":{}}"""
        service.syncLevelData()
        assertNull(levels.findByStageId("tr_26"))
        assertNull(cache.getCache<String>("level:commit"))
        files["activity_table.json"] = """
            {"zoneToActivity":{"act2mainss_zone1":"act"},"basicInfo":{"act":{"id":"act","name":"离解复合"}}}
        """.trimIndent()
        service.syncLevelData()
        assertEquals("离解复合", levels.findByStageId("tr_26")?.catTwo)
    }

    @Test
    fun cachesListAndFuzzyMatchesIncludingMissesSeparately() {
        assertNull(service.findByLevelIdFuzzy("camp"))
        levels.insertEntity(ArkLevelEntity(levelId = "level_camp_02"))
        assertNull(service.findByLevelIdFuzzy("camp"))
        assertEquals("level_camp_02", service.findByLevelIdFuzzy("camp_02")?.levelId)
        assertEquals("level_camp_02", service.arkLevelInfos.single().levelId)

        levels.deleteById(levels.findAll().single().id)
        assertEquals("level_camp_02", service.findByLevelIdFuzzy("camp_02")?.levelId)
        assertEquals("level_camp_02", service.arkLevelInfos.single().levelId)
    }

    @Test
    fun unchangedCommitSkipsTheTreeWalk() = runTest {
        prepareSync()
        service.syncLevelData()
        service.syncLevelData()

        assertEquals("new-sha", levels.findByStageId("camp_02")?.sha)
        assertEquals("\"2:root\"", stored["level:commit"])
        coVerify(exactly = 1) { github.getTrees(any(), "root") }
    }

    @Test
    fun importsTutorialMapsEvenWhenTheUpstreamCommitHasNotChanged() = runTest {
        val tutorial = "tr_01-obt-training-level_training_1.json"
        val tutorialSub = "tr_s_1-obt-training-level_training_sub_1.json"
        val activityTutorial = "tr_26-obt-training-level_training_26.json"
        prepareSync(
            GithubTree(tutorial, "", "blob", "tutorial-sha", null),
            GithubTree(tutorialSub, "", "blob", "tutorial-sub-sha", null),
            GithubTree(activityTutorial, "", "blob", "tutorial-activity-sha", null),
            GithubTree("guide_01-obt-guide-level_guide_01.json", "", "blob", "guide-sha", null),
        )
        val existing = levels.insertEntity(
            ArkLevelEntity(
                levelId = "obt/campaign/level_camp_02",
                stageId = "camp_02",
                sha = "new-sha",
                catOne = ArkLevelType.CAMPAIGN.display,
                catTwo = "炎国",
                catThree = "龙门外环",
                name = "龙门外环",
                updatedAt = LocalDateTime.of(2025, 1, 1, 0, 0),
            ),
        )
        cache.setData("level:commit", "root")
        files["stage_table.json"] = """
            {"stages":{
                "tr_01":{"levelId":"Obt/Training/level_training_1","stageId":"tr_01","zoneId":"main_0","code":"TR-1"},
                "tr_s_1":{"levelId":"Obt/Training/level_training_sub_1","stageId":"tr_s_1","zoneId":"main_0","code":"TR-S-1"},
                "tr_26":{"levelId":"Obt/Training/level_training_26","stageId":"tr_26","zoneId":"act2mainss_zone1","code":"TR-26"}
            }}
        """.trimIndent()
        files["zone_table.json"] = """
            {"zones":{
                "main_0":{"zoneID":"main_0","zoneNameFirst":"序章","zoneNameSecond":"黑暗时代·上"},
                "act2mainss_zone1":{"zoneID":"act2mainss_zone1","zoneNameFirst":"Dissociative Recombination","zoneNameSecond":"离解复合"}
            }}
        """.trimIndent()
        files["activity_table.json"] = """
            {"zoneToActivity":{"act2mainss_zone1":"act"},"basicInfo":{"act":{"id":"act","name":"离解复合"}}}
        """.trimIndent()
        files[tutorial] = """
            {"levelId":"obt/training/level_training_1","stageId":"tr_01","code":"TR-1","name":"战地医疗","width":7,"height":6}
        """.trimIndent()
        files[tutorialSub] = """
            {"levelId":"obt/training/level_training_sub_1","stageId":"tr_s_1","code":"TR-S-1","name":"综合作战训练1","width":8,"height":6}
        """.trimIndent()
        files[activityTutorial] = """
            {"levelId":"obt/training/level_training_26","stageId":"tr_26","code":"TR-26","name":"内在威胁"}
        """.trimIndent()

        service.syncLevelData()
        service.syncLevelData()

        val tr = service.arkLevelInfos.single { it.stageId == "tr_01" }
        assertEquals("训练关卡", tr.catOne)
        assertEquals("序章 黑暗时代·上", tr.catTwo)
        assertEquals("TR-1", tr.catThree)
        assertEquals("战地医疗", tr.name)
        assertEquals(7, tr.width)
        assertEquals(6, tr.height)
        assertEquals("TR-S-1", service.arkLevelInfos.single { it.stageId == "tr_s_1" }.catThree)
        assertEquals("离解复合", service.arkLevelInfos.single { it.stageId == "tr_26" }.catTwo)
        assertEquals(4, service.arkLevelInfos.size)
        assertEquals(existing, levels.findByStageId("camp_02"))
        coVerify(exactly = 0) { github.getRaw(match { it.endsWith("/camp.json") }, any()) }
        assertEquals("2:root", cache.getCache<String>("level:commit"))
        coVerify(exactly = 1) { github.getRaw(match { it.endsWith("/$tutorial") }, any()) }
        coVerify(exactly = 0) { github.getRaw(match { it.endsWith("/guide_01-obt-guide-level_guide_01.json") }, any()) }
        verify(exactly = 1) { v2.onArkLevelsChanged() }
    }

    @Test
    fun retriesTutorialMapsWhenGameDataHasNotArrived() = runTest {
        val tutorial = "tr_25-obt-training-level_training_25.json"
        prepareSync(GithubTree(tutorial, "", "blob", "tutorial-sha", null))
        files[tutorial] = """
            {"levelId":"obt/training/level_training_25","stageId":"tr_25","code":"TR-25","name":"特殊环境适应作战"}
        """.trimIndent()

        // 地图已发布，stage_table 仍是旧版本。
        service.syncLevelData()
        assertNull(levels.findByStageId("tr_25"))
        assertNull(cache.getCache<String>("level:commit"))

        files["stage_table.json"] = """
            {"stages":{"tr_25":{
                "levelId":"Obt/Training/level_training_25","stageId":"tr_25","zoneId":"main_14","code":"TR-25"
            }}}
        """.trimIndent()
        files["activity_table.json"] = """
            {"zoneToActivity":{"main_14":"act"},"basicInfo":{"act":{"id":"act","name":"慈悲灯塔"}}}
        """.trimIndent()
        files["zone_table.json"] = """
            {"zones":{"main_14":{"zoneID":"main_14","zoneNameFirst":"","zoneNameSecond":null}}}
        """.trimIndent()

        // 有活动关联但还没有完整章节名，仍不应永久保存错误的分组。
        service.syncLevelData()
        assertNull(levels.findByStageId("tr_25"))
        assertNull(cache.getCache<String>("level:commit"))

        files["zone_table.json"] = """
            {"zones":{"main_14":{"zoneID":"main_14","zoneNameFirst":"第十四章","zoneNameSecond":"慈悲灯塔"}}}
        """.trimIndent()
        service.syncLevelData()
        assertEquals("第十四章 慈悲灯塔", levels.findByStageId("tr_25")?.catTwo)
        assertEquals("2:root", cache.getCache<String>("level:commit"))
        coVerify(exactly = 3) { github.getRaw(match { it.endsWith("/$tutorial") }, any()) }
        coVerify(exactly = 1) { github.getRaw(match { it.endsWith("/camp.json") }, any()) }
    }

    @Test
    fun partialSyncInvalidatesSnapshotsAndRetriesFailedTiles() = runTest {
        prepareSync(GithubTree("retry +#.json", "", "blob", "retry-sha", null))
        val encoded = "retry%20%2B%23.json"
        files[encoded] = "invalid"
        service.syncLevelData()

        assertEquals("new-sha", levels.findByStageId("camp_02")?.sha)
        verify { v2.onArkLevelsChanged() }
        assertNull(cache.getCache<String>("level:commit"))

        files[encoded] = files.getValue("camp.json").replace("camp_02", "camp_03")
        service.syncLevelData()
        assertEquals("retry-sha", levels.findByStageId("camp_03")?.sha)
        assertEquals("2:root", cache.getCache<String>("level:commit"))
        coVerify(exactly = 1) { github.getRaw(match { it.endsWith("/camp.json") }, any()) }
    }

    @Test
    fun cancelledSyncDoesNotAdvanceCommit() = runTest {
        prepareSync()
        coEvery { github.getRaw(match { it.endsWith("/camp.json") }, any()) } throws CancellationException()
        assertFailsWith<CancellationException> { service.syncLevelData() }
        assertNull(cache.getCache<String>("level:commit"))
    }

    private fun stubOpenStages() {
        coEvery { github.getContents(any(), "resource") } returns listOf(
            GithubContent("stages.json", "resource/stages.json", "sha", 42, "file", "https://example.org/stages.json", "", ""),
        )
        files["stages.json"] = """[{"code":"CB-EX8","stageId":"act5d0_ex08"}]"""
    }

    @Test
    fun failedOrCancelledActivityWritesDoNotAdvanceStageSha() = runTest {
        stubOpenStages()
        levels.insertEntity(ArkLevelEntity(stageId = "act5d0_01", catOne = ArkLevelType.ACTIVITIES.display, isOpen = false))
        val repository = spyk(levels)
        val refresh = serviceWith(repository)

        every { repository.updateOpenStatus(any()) } throws IllegalStateException("write failed")
        refresh.updateActivitiesOpenStatus()
        assertNull(cache.getCache<String>("level:stages:sha"))

        every { repository.updateOpenStatus(any()) } throws CancellationException()
        assertFailsWith<CancellationException> { refresh.updateActivitiesOpenStatus() }
        assertNull(cache.getCache<String>("level:stages:sha"))
    }

    @Test
    fun openStageOpensTheWholeActivity() = runTest {
        stubOpenStages()
        val closed = ArkLevelEntity(stageId = "act5d0_01", catOne = ArkLevelType.ACTIVITIES.display, isOpen = false)
        levels.insertEntity(closed.copy(closeTime = LocalDateTime.of(2025, 1, 1, 0, 0)))

        service.updateActivitiesOpenStatus()

        val reopened = levels.findByStageId("act5d0_01")!!
        assertEquals(true, reopened.isOpen)
        assertNull(reopened.closeTime)
    }

    @Test
    fun expiredCrisisClosesAtTheSeasonEnd() = runTest {
        levels.insertEntity(ArkLevelEntity(stageId = "crisis_v2_1_01", catOne = ArkLevelType.RUNE.display, isOpen = true))
        files["crisis_v2_table.json"] = """
            {"seasonInfoDataMap":{"season_crisis_v2_1_01":{"seasonId":"season_crisis_v2_1_01","name":"test","startTs":0,"endTs":86400}}}
        """.trimIndent()

        service.updateCrisisV2OpenStatus()

        val level = levels.findByStageId("crisis_v2_1_01")
        assertEquals(false, level?.isOpen)
        assertEquals(LocalDateTime.of(1970, 1, 2, 0, 0), level?.closeTime)
    }

    @Test
    fun backfillClassifiesByPathNotShaAndSkipsCompletedRowsOnRetry() = runTest {
        coEvery { github.getCommitsOfPath(any(), any(), any()) } returns listOf(GithubCommit("root"))
        stubTileTree(
            GithubTree("old-activities-act-old.json", "", "blob", "current", null),
            GithubTree("guide_01-guide.json", "", "blob", "filtered", null),
        )
        val old = ArkLevelEntity(stageId = "old", levelId = "activities/act/old", sha = "current", updatedAt = null)
        levels.insertEntity(old.copy())
        levels.insertEntity(old.copy(sha = "previous"))
        levels.insertEntity(ArkLevelEntity(updatedAt = null))
        val fresh = levels.insertEntity(old.copy(stageId = "new", catOne = ArkLevelType.MAINLINE.display))
        val filtered = levels.insertEntity(old.copy(stageId = "guide_01", levelId = "guide"))
        val existing = levels.insertEntity(old.copy(updatedAt = LocalDateTime.of(2020, 1, 1, 0, 0)))

        val stat = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)
        assertEquals(UpdatedAtBackfillStat(scanned = 5, inWindow = 2, outOfWindow = 3, written = 5), stat)
        assertEquals(existing, levels.findById(existing.id))
        val lite = levels.findAllUpdatedSince(ArkLevelV2Service.liteWindowStart())
        assertEquals(setOf(fresh.id, filtered.id), lite.map { it.id }.toSet())

        assertEquals(UpdatedAtBackfillStat(), service.backfillUpdatedAt(UpdatedAtBackfillSource.DAILY))
        coVerify(exactly = 1) { github.getCommitsOfPath(any(), any(), any()) }
        coVerify(exactly = 0) { github.getRaw(any(), any()) }
        verify(exactly = 1) { v2.onArkLevelsChanged() }
    }

    @Test
    fun backfillLeavesRowsPendingWhenTheBoundaryCannotBeLoaded() = runTest {
        val row = levels.insertEntity(ArkLevelEntity(updatedAt = null))
        coEvery { github.getCommitsOfPath(any(), any(), any()) } throws IllegalStateException("offline") andThen emptyList()

        for (source in listOf(UpdatedAtBackfillSource.STARTUP, UpdatedAtBackfillSource.DAILY)) {
            assertEquals(UpdatedAtBackfillStat(scanned = 1), service.backfillUpdatedAt(source))
            assertNull(levels.findById(row.id)!!.updatedAt)
        }
        verify(exactly = 0) { v2.onArkLevelsChanged() }
    }

    @Test
    fun backfillDoesNotOverwriteAConcurrentSyncOrRefreshSnapshots() = runTest {
        coEvery { github.getCommitsOfPath(any(), any(), any()) } returns listOf(GithubCommit("root"))
        stubTileTree()
        val row = levels.insertEntity(ArkLevelEntity(updatedAt = null))
        val concurrent = LocalDateTime.of(2025, 1, 1, 0, 0)
        val racing = spyk(levels)
        every { racing.findAllNullUpdatedAt() } answers {
            val pending = levels.findAllNullUpdatedAt()
            levels.updateUpdatedAtByIds(listOf(row.id to concurrent))
            pending
        }

        val stat = serviceWith(racing).backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)
        assertEquals(UpdatedAtBackfillStat(scanned = 1, outOfWindow = 1), stat)
        assertEquals(concurrent, levels.findById(row.id)!!.updatedAt)
        verify(exactly = 0) { v2.onArkLevelsChanged() }
    }

    @Test
    fun unchangedStageFileStillAppliesToNewActivityRows() = runTest {
        stubOpenStages()
        service.updateActivitiesOpenStatus()
        levels.insertEntity(ArkLevelEntity(stageId = "act5d0_01", catOne = ArkLevelType.ACTIVITIES.display))
        levels.insertEntity(ArkLevelEntity(stageId = "act6d0_01", catOne = ArkLevelType.ACTIVITIES.display))
        service.updateActivitiesOpenStatus()

        assertEquals(true, levels.findByStageId("act5d0_01")?.isOpen)
        val closed = levels.findByStageId("act6d0_01")!!
        assertEquals(false, closed.isOpen)
        assertNotNull(closed.closeTime)

        levels.insertEntity(ArkLevelEntity(catOne = ArkLevelType.MAINLINE.display))
        service.updateActivitiesOpenStatus()
        coVerify(exactly = 2) { github.getRaw("https://example.org/stages.json", any()) }
    }
}
