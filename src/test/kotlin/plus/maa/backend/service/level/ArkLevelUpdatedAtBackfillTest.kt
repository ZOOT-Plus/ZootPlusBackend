package plus.maa.backend.service.level

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.repository.entity.github.GithubCommit
import plus.maa.backend.repository.entity.github.GithubTree
import plus.maa.backend.repository.entity.github.GithubTrees
import plus.maa.backend.repository.ktorm.ArkLevelRepository
import java.time.LocalDateTime

/** 只提供提交和目录树，回填不应下载地图文件。 */
class ArkLevelUpdatedAtBackfillTest : TestDbSupport() {
    private val repository = ArkLevelRepository(jdbi)
    private val githubRepo = mockk<GithubRepository>(relaxed = true)
    private val eventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)
    private val service = ArkLevelService(
        properties = MaaCopilotProperties(),
        githubRepo = githubRepo,
        redisCache = mockk<RedisCache>(relaxed = true),
        arkLevelRepo = repository,
        arkLevelEntityConverter = ArkLevelEntityConverter(),
        eventPublisher = eventPublisher,
    )

    private val properties = MaaCopilotProperties()

    private val boundaryCommit = GithubCommit(sha = "boundary-commit")
    private val resourceTreeSha = "tree-resource"
    private val tilePosTreeSha = "tree-tile-pos"

    private fun tree(path: String, sha: String, type: String = "blob") = GithubTree(
        path = path,
        mode = "100644",
        type = type,
        sha = sha,
        url = "https://api.github.com/placeholder/$path",
    )

    private fun stubBoundaryTrees(filePaths: List<String> = listOf("old-activities-act-old.json")) {
        coEvery { githubRepo.getCommitsOfPath(any(), any(), any()) } returns listOf(boundaryCommit)
        coEvery { githubRepo.getTrees(any(), boundaryCommit.sha) } returns GithubTrees(
            sha = boundaryCommit.sha,
            url = "https://api.github.com/placeholder/root",
            tree = listOf(tree("resource", resourceTreeSha, type = "tree")),
        )
        coEvery { githubRepo.getTrees(any(), resourceTreeSha) } returns GithubTrees(
            sha = resourceTreeSha,
            url = "https://api.github.com/placeholder/resource",
            tree = listOf(tree("Arknights-Tile-Pos", tilePosTreeSha, type = "tree")),
        )
        coEvery { githubRepo.getTrees(any(), tilePosTreeSha) } returns GithubTrees(
            sha = tilePosTreeSha,
            url = "https://api.github.com/placeholder/tile-pos",
            tree = filePaths.mapIndexed { index, path -> tree(path, "blob-sha-$index") },
        )
    }

    private fun insert(
        stageId: String?,
        sha: String,
        updatedAt: LocalDateTime? = null,
        catOne: String = ArkLevelType.ACTIVITIES.display,
    ): ArkLevelEntity = repository.insertEntity(
        ArkLevelEntity(
            levelId = "activities/act/$stageId", stageId = stageId, sha = sha,
            catOne = catOne, catTwo = "活动", catThree = "C-1", name = "关卡",
            width = 1, height = 1, updatedAt = updatedAt,
        ),
    )

    @Test
    fun splitsRowsIntoWindowAndOutOfWindowByFilePresence() = runTest {
        stubBoundaryTrees()
        val old = insert(stageId = "old", sha = "blob-sha-0")
        val fresh = insert(stageId = "new", sha = "blob-sha-99")

        val stat = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertEquals(2, stat.scanned)
        assertEquals(1, stat.inWindow, "文件名不在边界 tree 里的行 = 窗口内新增")
        assertEquals(1, stat.outOfWindow)
        assertEquals(2, stat.written)

        val windowStart = ArkLevelV2Service.liteWindowStart()
        val freshUpdatedAt = repository.findById(fresh.id)!!.updatedAt!!
        val oldUpdatedAt = repository.findById(old.id)!!.updatedAt!!
        assertTrue(freshUpdatedAt >= windowStart, "窗口内的行必须落在 lite 窗口内，实测 $freshUpdatedAt")
        assertTrue(oldUpdatedAt < windowStart, "窗口外的行必须落在窗口外，实测 $oldUpdatedAt")
        assertEquals(setOf(fresh.id), repository.findAllUpdatedSince(windowStart).map { it.id }.toSet())
    }

    @Test
    fun staleRowOfAModifiedFileStaysOutOfWindow() = runTest {
        // 边界树只含最新版本的 SHA，但同一路径的旧版本也应排除在窗口外。
        stubBoundaryTrees() // 边界树里 old 文件的 sha = blob-sha-0
        val staleRow = insert(stageId = "old", sha = "sha-before-modification")
        val currentRow = insert(stageId = "old", sha = "blob-sha-0")

        val stat = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertEquals(0, stat.inWindow, "修改前版本的旧行不是新增关卡，不得进入 lite")
        assertEquals(2, stat.outOfWindow)
        val windowStart = ArkLevelV2Service.liteWindowStart()
        assertTrue(repository.findById(staleRow.id)!!.updatedAt!! < windowStart, "旧行必须落在窗口外")
        assertTrue(repository.findById(currentRow.id)!!.updatedAt!! < windowStart)
        assertEquals(
            emptySet<Long>(),
            repository.findAllUpdatedSince(windowStart).map { it.id }.toSet(),
            "lite 不得包含修改前的旧版本行",
        )
    }

    @Test
    fun rowsWithoutUpstreamFileNameFallOutOfWindow() = runTest {
        stubBoundaryTrees()
        val row = repository.insertEntity(
            ArkLevelEntity(
                levelId = null, stageId = null, sha = "sha-x",
                catOne = ArkLevelType.ACTIVITIES.display, catTwo = "活动", catThree = "C-1", name = "关卡",
                width = 1, height = 1, updatedAt = null,
            ),
        )

        val stat = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertEquals(1, stat.outOfWindow)
        assertEquals(0, stat.inWindow)
        assertTrue(
            repository.findById(row.id)!!.updatedAt!! < ArkLevelV2Service.liteWindowStart(),
            "无法定位文件的行落在窗口外",
        )
    }

    @Test
    fun keepsRowsThatAlreadyHaveUpdatedAt() = runTest {
        stubBoundaryTrees()
        val existing = LocalDateTime.of(2026, 1, 2, 3, 4, 5, 0)
        val filled = insert(stageId = "old", sha = "blob-sha-0", updatedAt = existing)
        val blank = insert(stageId = "new", sha = "blob-sha-99")

        val stat = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertEquals(1, stat.scanned, "只有 NULL 行进入回填")
        assertEquals(existing, repository.findById(filled.id)!!.updatedAt, "已有值不被改写")
        assertNotNull(repository.findById(blank.id)!!.updatedAt)
    }

    @Test
    fun noPendingRowMeansNoApiCall() = runTest {
        insert(stageId = "old", sha = "blob-sha-0", updatedAt = LocalDateTime.now())

        val stat = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertEquals(UpdatedAtBackfillStat(), stat)
        coVerify(exactly = 0) { githubRepo.getCommitsOfPath(any(), any(), any()) }
        coVerify(exactly = 0) { githubRepo.getTrees(any(), any()) }
    }

    @Test
    fun isIdempotentAcrossRepeatedRuns() = runTest {
        stubBoundaryTrees()
        insert(stageId = "old", sha = "blob-sha-0")
        insert(stageId = "new", sha = "blob-sha-99")

        val first = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)
        val second = service.backfillUpdatedAt(UpdatedAtBackfillSource.DAILY)

        assertEquals(2, first.written)
        assertEquals(0, second.scanned, "第二次已无待回填行")
        coVerify(exactly = 1) { githubRepo.getCommitsOfPath(any(), any(), any()) }
    }

    @Test
    fun keepsRowsNullWhenGithubIsUnavailable() = runTest {
        coEvery { githubRepo.getCommitsOfPath(any(), any(), any()) } throws IllegalStateException("github down")
        val row = insert(stageId = "old", sha = "blob-sha-0")

        val stat = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertEquals(1, stat.scanned)
        assertEquals(0, stat.written)
        assertNull(repository.findById(row.id)!!.updatedAt, "失败时行保持 NULL，留待下次执行")
    }

    @Test
    fun keepsRowsNullWhenBoundaryCommitIsMissing() = runTest {
        coEvery { githubRepo.getCommitsOfPath(any(), any(), any()) } returns emptyList()
        val row = insert(stageId = "old", sha = "blob-sha-0")

        val stat = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertEquals(1, stat.scanned)
        assertEquals(0, stat.written)
        assertNull(repository.findById(row.id)!!.updatedAt)
    }

    @Test
    fun doesNotOverwriteRowWrittenByConcurrentSync() = runTest {
        // 在读取待回填行和条件更新之间插入一次并发写入。
        stubBoundaryTrees()
        val row = insert(stageId = "old", sha = "blob-sha-0")
        val concurrent = LocalDateTime.of(2026, 9, 25, 3, 0, 0)
        val racing = mockk<ArkLevelRepository> {
            every { countNullUpdatedAt() } answers { repository.countNullUpdatedAt() }
            every { findAllNullUpdatedAt() } answers {
                val blanks = repository.findAllNullUpdatedAt()
                repository.updateUpdatedAtByIds(listOf(row.id to concurrent))
                blanks
            }
            every { updateUpdatedAtByIds(any()) } answers { repository.updateUpdatedAtByIds(firstArg()) }
        }

        val stat = serviceWith(racing).backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertEquals(1, stat.scanned)
        assertEquals(0, stat.written, "目标行已被并发写入，条件更新影响 0 行")
        assertEquals(concurrent, repository.findById(row.id)!!.updatedAt, "并发写入的值不被回填覆盖")
    }

    @Test
    fun fillsAllTypesAndLiteIgnoresType() = runTest {
        stubBoundaryTrees()
        val mainline = insert(stageId = "main_01-07", sha = "blob-sha-0", catOne = ArkLevelType.MAINLINE.display)
        val freshActivity = insert(stageId = "new", sha = "blob-sha-99")

        service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertNotNull(repository.findById(mainline.id)!!.updatedAt, "非活动关卡也要回填")
        val windowStart = ArkLevelV2Service.liteWindowStart()
        val lite = repository.findAllUpdatedSince(windowStart)
        assertEquals(setOf(freshActivity.id, mainline.id), lite.map { it.id }.toSet(), "lite 不按类型过滤")
    }

    @Test
    fun excludesFilteredUpstreamFilesFromBoundarySet() = runTest {
        // 目录中只有同步时排除的文件，等价于没有旧地图。
        stubBoundaryTrees(filePaths = listOf("overview.json", "roguelike/ro1.json", "tr_01.json"))
        val row = insert(stageId = "new", sha = "blob-sha-99")

        val stat = service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        assertEquals(1, stat.inWindow, "被同步逻辑排除的文件不参与判定")
        assertEquals(0, stat.outOfWindow)
        assertNotNull(repository.findById(row.id)!!.updatedAt)
    }

    @Test
    fun usesConfiguredTilePosPathWhenWalkingTrees() = runTest {
        stubBoundaryTrees()
        insert(stageId = "old", sha = "blob-sha-0")

        service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        coVerify(exactly = 1) { githubRepo.getTrees(properties.github.token, boundaryCommit.sha) }
        coVerify(exactly = 1) { githubRepo.getTrees(properties.github.token, resourceTreeSha) }
        coVerify(exactly = 1) { githubRepo.getTrees(properties.github.token, tilePosTreeSha) }
    }

    private fun serviceWith(repository: ArkLevelRepository): ArkLevelService = ArkLevelService(
        properties = MaaCopilotProperties(),
        githubRepo = githubRepo,
        redisCache = mockk<RedisCache>(relaxed = true),
        arkLevelRepo = repository,
        arkLevelEntityConverter = ArkLevelEntityConverter(),
        eventPublisher = eventPublisher,
    )

    @Test
    fun publishesSyncEventWhenRowsAreWritten() = runTest {
        stubBoundaryTrees()
        insert(stageId = "old", sha = "blob-sha-0")
        insert(stageId = "new", sha = "blob-sha-99")

        service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        verify(exactly = 1) { eventPublisher.publishEvent(ArkLevelsSyncedEvent) }
    }

    @Test
    fun noSyncEventWhenNothingIsWritten() = runTest {
        insert(stageId = "old", sha = "blob-sha-0", updatedAt = LocalDateTime.now())

        service.backfillUpdatedAt(UpdatedAtBackfillSource.STARTUP)

        verify(exactly = 0) { eventPublisher.publishEvent(ArkLevelsSyncedEvent) }
    }
}
