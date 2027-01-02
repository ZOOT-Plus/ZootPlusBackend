package plus.maa.backend.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import org.jdbi.v3.core.statement.UnableToExecuteStatementException
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.controller.request.copilot.CopilotQueriesRequest
import plus.maa.backend.controller.request.copilot.CopilotRatingReq
import plus.maa.backend.controller.request.copilot.PrtsCUDRequest
import plus.maa.backend.repository.CommentsAreaRepository
import plus.maa.backend.repository.CopilotQueryRequest
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.RatingRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.UserRepository
import plus.maa.backend.repository.entity.CommentsAreaEntity
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.CopilotSetStatus
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class CopilotWriteTest : TestDbSupport() {
    private val repo = CopilotRepository(jdbi)
    private val comments = CommentsAreaRepository(jdbi)
    private val ratings = spyk(RatingService(RatingRepository(jdbi)))
    private val levels = mockk<ArkLevelService> {
        every { findByLevelIdFuzzy(any()) } returns null
    }
    private val redis = mockk<RedisCache>(relaxed = true)
    private val service = CopilotService(
        repo, ratings, httpJson, levels, redis, mockk(relaxed = true),
        LocalCaches(), comments, MaaCopilotProperties(), mockk(relaxed = true), mockk(relaxed = true),
        Runnable::run,
    )

    @BeforeEach
    fun activateUploader() {
        UserRepository(
            jdbi,
        ).insertEntity(UserEntity(userId = 7, email = "author@example.org", activated = true, pwdUpdateTime = java.time.Instant.EPOCH))
    }

    private val content = """{"stage_name":"s1","minimum_required":"v4.0.0","opers":[],"actions":[]}"""

    @Test
    fun mixedCacheHitsPreserveCommentCountsOnThisAndLaterQueries() {
        val a = repo.insertEntity(CopilotEntity(content = content)).copilotId
        val b = repo.insertEntity(CopilotEntity(content = content)).copilotId
        comments.insertEntity(CommentsAreaEntity(copilotId = a))
        fun counts(vararg ids: Long) = service.queriesCopilot(null, CopilotQueriesRequest(copilotIds = ids.toList()))
            .data.associate { it.id to it.commentsCount }

        assertEquals(mapOf(a to 1L), counts(a))
        assertEquals(mapOf(a to 1L, b to 0L), counts(a, b))
        assertEquals(mapOf(a to 1L), counts(a))
    }

    @Test
    fun uploadDefaultsToPublicAndEditingWithoutStatusKeepsCurrentVisibility() {
        val id = service.upload(7, PrtsCUDRequest(content))
        assertEquals(CopilotSetStatus.PUBLIC, repo.findById(id)!!.status)
        service.update(7, PrtsCUDRequest(content, id, CopilotSetStatus.PRIVATE))
        assertEquals(CopilotSetStatus.PRIVATE, repo.findById(id)!!.status)

        val changed = content.replace("s1", "s2")
        service.update(7, PrtsCUDRequest(changed, id))
        val edited = repo.findById(id)!!
        assertEquals("s2", edited.stageName)
        assertEquals(changed, edited.content)
        assertEquals(CopilotSetStatus.PRIVATE, edited.status)

        service.update(7, PrtsCUDRequest(changed, id, CopilotSetStatus.PUBLIC))
        assertEquals(CopilotSetStatus.PUBLIC, repo.findById(id)!!.status)
    }

    @Test
    fun operatorInsertFailureRollsBackUploadAndEdit() {
        // JSON 可以保存转义的 NUL，解码后的干员名不能写入 PostgreSQL text。
        val invalid = content.replace(""""opers":[]""", """"opers":[{"name":"\u0000"}]""")
        assertFailsWith<UnableToExecuteStatementException> { service.upload(7, PrtsCUDRequest(invalid)) }
        assertEquals(0, repo.count())

        val original = content.replace(""""opers":[]""", """"opers":[{"name":"能天使"}]""")
        val id = service.upload(7, PrtsCUDRequest(original))
        assertFailsWith<UnableToExecuteStatementException> {
            service.update(7, PrtsCUDRequest(invalid, id, CopilotSetStatus.PRIVATE))
        }
        val unchanged = repo.queryCopilots(CopilotQueryRequest(includeOps = listOf("能天使"))).first.single()
        assertEquals(original, unchanged.content)
        assertEquals(CopilotSetStatus.PUBLIC, unchanged.status)
    }

    @Test
    fun switchesAndDeletionPreserveVisibilityAndCounts() {
        val id = repo.insertEntity(CopilotEntity(uploaderId = 7, status = CopilotSetStatus.PRIVATE, likeCount = 3)).copilotId
        val before = repo.findById(id)!!
        service.notificationStatus(7, id, true)
        val notified = before.copy(notification = true)
        assertEquals(notified, repo.findById(id))
        service.commentStatus(7, id, CommentStatus.DISABLED)
        val disabled = notified.copy(commentStatus = CommentStatus.DISABLED)
        assertEquals(disabled, repo.findById(id))
        service.delete(7, id)
        val deleted = repo.findById(id)!!
        assertNotNull(deleted.deleteTime)
        assertEquals(disabled.copy(delete = true, deleteTime = deleted.deleteTime), deleted)
    }

    // 在写评分期间让作者先完成一次修改，固定两次操作的顺序，避免依赖线程调度。
    @Test
    fun ratingMustNotRepublishPrivateCopilot() {
        val id = repo.insertEntity(CopilotEntity(uploaderId = 7, content = "{}")).copilotId
        every { ratings.rateCopilot(any(), any(), any()) } answers {
            service.update(7, PrtsCUDRequest(content, id, CopilotSetStatus.PRIVATE))
            assertEquals(CopilotSetStatus.PRIVATE, repo.findById(id)!!.status)
            callOriginal()
        }
        service.rates("123", CopilotRatingReq(id, "Like"))
        val updated = repo.findById(id)!!
        assertEquals(CopilotSetStatus.PRIVATE, updated.status)
        assertEquals("s1", updated.stageName)
        assertEquals(1L, updated.likeCount)
    }

    @Test
    fun inFlightRatingChangesOnlyRatingFieldsWhenAuthorDeletesCopilot() {
        val id = repo.insertEntity(CopilotEntity(uploaderId = 7, content = "{}")).copilotId
        every { ratings.rateCopilot(any(), any(), any()) } answers {
            service.delete(7, id)
            assertEquals(true, repo.findById(id)!!.delete)
            callOriginal()
        }
        service.rates("123", CopilotRatingReq(id, "Like"))
        val updated = repo.findById(id)!!
        assertEquals(true, updated.delete)
        assertNotNull(updated.deleteTime)
        assertEquals(1L, updated.likeCount)
        assertEquals(1.0, updated.ratingRatio)
    }

    @Test
    fun repeatedRatingOnlyCountsOnceAndDeletedCopilotsStillRejectIt() {
        val id = repo.insertEntity(CopilotEntity(uploaderId = 7)).copilotId
        val like = CopilotRatingReq(id, "Like")
        repeat(2) { service.rates("123", like) }
        val updated = repo.findById(id)!!
        assertEquals(1L, updated.likeCount)
        assertEquals(10, updated.ratingLevel)
        assertEquals(1.0, updated.ratingRatio)

        service.delete(7, id)
        val error = assertFailsWith<MaaResultException> { service.rates("123", like) }
        assertEquals(MaaStatusCode.COPILOT_NOT_FOUND, error.status)
        verify(exactly = 1) { redis.incZSet("rate:hot:copilotIds", id.toString(), 1.0, 100, 10800) }
    }

    @Test
    fun changedRatingUpdatesBothCountsAndRoundsTheRatioHalfUp() {
        val id = repo.insertEntity(CopilotEntity()).copilotId
        val dislike = CopilotRatingReq(id, "Dislike")
        repeat(4) { service.rates(it.toString(), dislike) }
        service.rates("0", CopilotRatingReq(id, "Like"))
        val updated = repo.findById(id)!!
        assertEquals(1L, updated.likeCount)
        assertEquals(3L, updated.dislikeCount)
        assertEquals(3, updated.ratingLevel)
        assertEquals(0.3, updated.ratingRatio)
    }
}
