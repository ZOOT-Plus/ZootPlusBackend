package plus.maa.backend.repository

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.repository.entity.RatingTarget
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType
import plus.maa.backend.service.model.RatingType
import java.time.LocalDateTime

class CopilotRepositoryTest : TestDbSupport() {
    private val repo = CopilotRepository(jdbi)
    private val time = LocalDateTime.of(2025, 1, 1, 12, 0)
    private val copilot = CopilotEntity(
        title = "作业",
        stageName = "1-7",
        uploaderId = 10,
        firstUploadTime = time,
        uploadTime = time,
        content = "{}",
    )

    @Test
    fun saveKeepsExplicitIdsAndBackfillsNewOnes() {
        val explicit = copilot.copy(
            copilotId = 42, type = CopilotType.VIDEO, views = 123, ratingLevel = 5, ratingRatio = 4.5,
            likeCount = 7, dislikeCount = 2, hotScore = 3.14, details = "details", uploadTime = time.plusDays(1),
            status = CopilotSetStatus.PRIVATE, commentStatus = CommentStatus.DISABLED, notification = true,
        )
        repo.save(explicit)
        assertEquals(explicit, repo.findById("42"))
        repo.save(copilot)
        assertEquals(1L, copilot.copilotId)
        assertEquals(copilot, repo.findById(copilot.copilotId))
    }

    @Test
    fun onlyUpdatesWithASnapshotPreserveConcurrentViews() {
        repo.insertEntity(copilot)
        val id = copilot.copilotId
        repeat(2) { repo.incrViews(id) }
        copilot.title = "edited"
        repo.updateEntity(copilot)
        val loaded = repo.findById(id)!!
        assertEquals(copilot.copy(views = 2), loaded)

        repo.incrViews(id)
        repo.save(loaded)
        assertEquals(loaded, repo.findById(id))

        repo.incrViews(id)
        CopilotRepository(jdbi).updateEntity(loaded)
        assertEquals(loaded, repo.findById(id))
    }

    @Test
    fun overlappingEditsToTheSameCopilotKeepTheirOwnSnapshots() {
        val id = repo.insertEntity(copilot).copilotId
        val settings = repo.findById(id)!!
        val edit = repo.findById(id)!!
        edit.status = CopilotSetStatus.PRIVATE
        edit.title = "private"
        repo.updateEntity(edit)

        settings.notification = true
        repo.updateEntity(settings)
        assertEquals(edit.copy(notification = true), repo.findById(id))
    }

    @Test
    fun activeQueriesRequireExplicitlyNonDeletedRows() {
        val first = repo.insertEntity(copilot.copy())
        val deleted = repo.insertEntity(copilot.copy())
        deleted.delete = true
        repo.updateEntity(deleted)
        val last = repo.insertEntity(copilot.copy())
        jdbi.useHandle<Exception> {
            it.execute(
                """INSERT INTO copilot (stage_name, uploader_id, views, rating_level, rating_ratio, title, content, "delete")
                   VALUES ('legacy', 1, 0, 0, 0, 'legacy', '{}', NULL)""",
            )
        }

        assertTrue(repo.existsById(first.copilotId))
        assertFalse(repo.existsById(999))
        assertEquals(deleted, repo.findById(deleted.copilotId))
        assertNull(repo.findNotDeletedCopilotId(deleted.copilotId))
        assertEquals(first, repo.findNotDeletedCopilotId(first.copilotId))
        assertEquals(setOf(first, last), repo.getNotDeletedQuery().toSet())
        assertEquals(2L, repo.countNotDeleted())
        assertEquals(first.copilotId, repo.findScorePage(0, 1).single().copilotId)
        assertEquals(last.copilotId, repo.findScorePage(first.copilotId + 1, 10).single().copilotId)
        val ids = listOf(first.copilotId, deleted.copilotId, 999)
        assertEquals(first.copilotId, repo.findScoreInputs(ids).single().copilotId)
        assertEquals(mapOf(first.copilotId to first.hotScore), repo.findHotScores(ids))
        assertTrue(repo.findScoreInputs(emptyList()).isEmpty())
    }

    @Test
    fun scorePageDefaultsLegacyNullUploadTimesToNow() {
        val id = repo.insertEntity(copilot.copy()).copilotId
        jdbi.useHandle<Exception> {
            it.execute("UPDATE copilot SET upload_time = NULL, first_upload_time = NULL WHERE copilot_id = ?", id)
        }
        val started = LocalDateTime.now()
        val score = repo.findScorePage(0, 10).single()
        val window = started..LocalDateTime.now()
        assertTrue(score.uploadTime in window)
        assertTrue(score.firstUploadTime in window)
    }

    @Test
    fun recommendationPagesProjectOnlyPublicActiveScriptsInIdOrder() {
        val first = repo.insertEntity(copilot.copy(details = "not needed", views = 104, likeCount = 31, dislikeCount = 2))
        repo.insertEntity(copilot.copy(status = CopilotSetStatus.PRIVATE))
        repo.insertEntity(copilot.copy(delete = true))
        repo.insertEntity(copilot.copy(type = CopilotType.VIDEO))
        val next = repo.insertEntity(copilot.copy())

        val ratings = RatingRepository(jdbi)
        val vote = RatingEntity(
            type = RatingTarget.COPILOT,
            key = first.copilotId.toString(),
            userId = "u1",
            rating = RatingType.LIKE,
            rateTime = time,
        )
        ratings.insertEntity(vote.copy())
        ratings.insertEntity(vote.copy(userId = "u2", rateTime = time.minusDays(1)))
        ratings.insertEntity(vote.copy(userId = "u3", rating = RatingType.DISLIKE, rateTime = time.plusDays(1)))
        ratings.insertEntity(vote.copy(type = RatingTarget.COMMENT, rateTime = time.plusDays(2)))

        val (projected, latestPositiveAt) = repo.findPublicRecommendationPage(0, 1).single()
        assertEquals(time, latestPositiveAt)
        assertEquals(first.copilotId, projected.copilotId)
        assertEquals(first.stageName, projected.stageName)
        assertEquals(first.title, projected.title)
        assertEquals(first.content, projected.content)
        assertEquals(first.firstUploadTime, projected.firstUploadTime)
        assertEquals(first.views, projected.views)
        assertEquals(first.likeCount, projected.likeCount)
        assertEquals(first.dislikeCount, projected.dislikeCount)
        assertNull(projected.details)
        val other = repo.findPublicRecommendationPage(first.copilotId, 1).single()
        assertEquals(next.copilotId, other.entity.copilotId)
        assertNull(other.latestPositiveAt)
        assertTrue(repo.findPublicRecommendationPage(next.copilotId, 1).isEmpty())
    }

    @Test
    fun backupPaginatesAllIdsButProjectsOnlyPublicContentAndHonorsIncrementalBoundaries() {
        val uploaded = repo.insertEntity(copilot.copy(uploadTime = time.plusDays(1)))
        val removed = repo.insertEntity(copilot.copy(delete = true, deleteTime = time.plusDays(1)))
        val old = repo.insertEntity(copilot.copy(type = CopilotType.VIDEO))
        repo.insertEntity(copilot.copy(status = CopilotSetStatus.PRIVATE))
        val unknown = repo.insertEntity(copilot.copy())
        jdbi.useHandle<Exception> { it.execute("""UPDATE copilot SET "delete" = NULL WHERE copilot_id = ?""", unknown.copilotId) }

        val changes = repo.findBackupPage(0, time.plusDays(1), 10)
        assertEquals(listOf(uploaded.copilotId, removed.copilotId), changes.map { it.copilotId })
        assertEquals(listOf(copilot.content, null), changes.map { it.content })
        assertEquals(changes, repo.findBackupPage(0, null, 2))
        val next = repo.findBackupPage(removed.copilotId, null, 10)
        assertEquals(old.copilotId, next.first().copilotId)
        assertEquals(listOf(old.content, null, null), next.map { it.content })
        assertTrue(repo.findBackupPage(unknown.copilotId, null, 1).isEmpty())
    }

    @Test
    fun replacingOperatorsRemovesOldNamesAndCanClearTheList() {
        val id = repo.insertEntity(copilot, listOf("Eyjafjalla", "SilverAsh")).copilotId
        fun matches(name: String) = repo.queryCopilots(CopilotQueryRequest(includeOps = listOf(name))).first.map { it.copilotId }
        assertEquals(listOf(id), matches("SilverAsh"))
        repo.updateContent(id, "1-7", "{}", null, null, null, listOf("Skadi"))
        assertTrue(matches("SilverAsh").isEmpty())
        assertEquals(listOf(id), matches("Skadi"))
        repo.updateContent(id, "1-7", "{}", null, null, null, emptyList())
        assertTrue(matches("Skadi").isEmpty())
    }

    @Test
    fun scoreBatchUpdatesOnlySpecifiedRows() {
        val first = repo.insertEntity(copilot.copy())
        val second = repo.insertEntity(copilot.copy())
        val other = repo.insertEntity(copilot.copy())
        repo.batchUpdateHotScores(mapOf(first.copilotId to 9.5, second.copilotId to 8.25))
        assertEquals(first.copy(hotScore = 9.5), repo.findById(first.copilotId))
        assertEquals(second.copy(hotScore = 8.25), repo.findById(second.copilotId))
        assertEquals(other, repo.findById(other.copilotId))
    }

    @Test
    fun queryCombinesVisibilityStageAndAuthorFilters() {
        val first = repo.insertEntity(copilot.copy())
        val hidden = repo.insertEntity(copilot.copy(type = CopilotType.VIDEO, status = CopilotSetStatus.PRIVATE, uploaderId = 11))
        val video = repo.insertEntity(copilot.copy(type = CopilotType.VIDEO, stageName = "2-8", uploaderId = 12))
        repo.insertEntity(copilot.copy(delete = true))
        insertFollow(1, 11)
        insertFollow(1, 12)

        fun rows(request: CopilotQueryRequest) = repo.queryCopilots(request).first
        assertEquals(listOf(video, hidden, first), rows(CopilotQueryRequest()))
        assertEquals(listOf(video), rows(CopilotQueryRequest(type = CopilotType.VIDEO, status = CopilotSetStatus.PUBLIC)))
        assertEquals(listOf(hidden, first), rows(CopilotQueryRequest(stageNames = listOf("1-7", "3-9"))))
        assertTrue(rows(CopilotQueryRequest(stageNameKeyword = "7")).isEmpty())
        assertEquals(listOf(hidden), rows(CopilotQueryRequest(stageNameKeyword = "%7", onlyFollowingUserId = 1)))
        assertTrue(rows(CopilotQueryRequest(onlyFollowingUserId = 99)).isEmpty())
        val ids = listOf(first.copilotId, video.copilotId)
        assertEquals(listOf(first), rows(CopilotQueryRequest(inUserIds = listOf(10, 11), inCopilotIds = ids)))
    }

    @Test
    fun operatorInclusionAndExclusionApplyToResultsAndCount() {
        repo.insertEntity(copilot.copy(), listOf("Eyjafjalla", "SilverAsh"))
        val second = repo.insertEntity(copilot.copy(), listOf("Eyjafjalla"))
        repo.insertEntity(copilot.copy())

        val query = CopilotQueryRequest(includeOps = listOf("Eyjafjalla"), notIncludeOps = listOf("SilverAsh"), limit = 1)
        assertEquals(listOf(second) to 1L, repo.queryCopilots(query))
    }

    @Test
    fun sortAndPaginationUseIdToBreakTiesAndKeepTotalBeyondLastPage() {
        val a = repo.insertEntity(copilot.copy(views = 20, hotScore = 3.0))
        val b = repo.insertEntity(copilot.copy(views = 30, hotScore = 3.0))
        val c = repo.insertEntity(copilot.copy(views = 10, hotScore = 1.0))
        val query = CopilotQueryRequest(orderBy = "hot", limit = 2)
        assertEquals(listOf(b, a) to 3L, assertSqlCount(2) { repo.queryCopilots(query) })
        assertEquals(listOf(c) to 3L, assertSqlCount(1) { repo.queryCopilots(query.copy(page = 2)) })
        assertEquals(emptyList<CopilotEntity>() to 3L, assertSqlCount(2) { repo.queryCopilots(query.copy(page = 3)) })
        val exact = query.copy(inCopilotIds = listOf(a.copilotId, b.copilotId))
        assertEquals(listOf(b, a) to 2L, assertSqlCount(1) { repo.queryCopilots(exact) })
        assertEquals(0L, assertSqlCount(1) { repo.queryCopilots(query.copy(inCopilotIds = listOf(999))) }.second)
        assertEquals(listOf(c, a, b), repo.queryCopilots(CopilotQueryRequest(orderBy = "views", desc = false)).first)
        assertEquals(listOf(a, b, c), repo.queryCopilots(CopilotQueryRequest(orderBy = "unknown", desc = false)).first)
    }

    @Test
    fun `document search combines terms with AND and ignores operators`() {
        val a = repo.insertEntity(copilot.copy(title = "alpha beta gamma"))
        val b = repo.insertEntity(copilot.copy(title = "delta", details = "alpha gamma", stageName = "2-8"))
        val c = repo.insertEntity(copilot.copy(title = "alpha beta", details = "zeta"))
        repo.insertEntity(copilot.copy(title = "alpha gamma", delete = true))

        fun search(text: String) = repo.queryCopilots(CopilotQueryRequest(documentKeyword = text)).first
        assertEquals(listOf(b, a), search("alpha,gamma"))
        assertEquals(listOf(b, a), search("\"alpha gamma\""))
        assertEquals(listOf(c), search("alpha zeta"))
        assertTrue(search("alpha or gamma").isEmpty())
        assertTrue(search("!!!").isEmpty())
        assertEquals(listOf(c, b, a), search("   "))
        val query = CopilotQueryRequest(documentKeyword = "alpha gamma", page = 2, limit = 1)
        assertEquals(listOf(a) to 2L, repo.queryCopilots(query))
    }

    /** 索引与查询表达式不一致时 SQL 仍能执行，但无法使用 GIN 索引。 */
    @Test
    fun `gin index expression in the zhparser migration matches the query expression`() {
        val sql = requireNotNull(javaClass.classLoader.getResourceAsStream("db/migration/V4__zhparser_document_search.sql")) {
            "迁移文件 db/migration/V4__zhparser_document_search.sql 不在 classpath 上"
        }.use { it.readBytes().toString(Charsets.UTF_8) }

        assertTrue(
            normalizeSql(sql).contains(normalizeSql(CopilotDocumentSearch.DOCUMENT_TSV)),
            "索引表达式与 CopilotDocumentSearch.DOCUMENT_TSV 不一致，查询将用不上 GIN 索引",
        )
    }

    private fun normalizeSql(text: String): String = text.replace(Regex("\\s+"), " ")
        .replace(", ", ",")
        .replace("( ", "(")
        .replace(" )", ")")

    @Test
    fun missingChineseConfigurationFallsBackToLiteralSubstringSearch() {
        val a = repo.insertEntity(copilot.copy(title = "Alpha Beta Gamma"))
        val b = repo.insertEntity(copilot.copy(title = "delta", details = "alpha gamma"))
        val c = repo.insertEntity(copilot.copy(title = "100% solid"))
        jdbi.useHandle<Exception> { it.execute("DROP TEXT SEARCH CONFIGURATION chinese_zh") }
        try {
            fun search(text: String) = repo.queryCopilots(CopilotQueryRequest(documentKeyword = text)).first
            assertEquals(listOf(a), search("lpha Bet"))
            assertEquals(listOf(b), search("alpha gamma"))
            assertEquals(listOf(c), search("%"))
        } finally {
            jdbi.useHandle<Exception> { it.execute("CREATE TEXT SEARCH CONFIGURATION chinese_zh (COPY = pg_catalog.simple)") }
        }
    }
}
