package plus.maa.backend.task

import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.RatingRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.repository.entity.RatingTarget
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.model.RatingType
import java.time.LocalDateTime
import kotlin.math.ln

class CopilotScoreRefreshTaskTest : TestDbSupport() {
    private val copilotRepo = spyk(CopilotRepository(jdbi))
    private val ratingRepo = spyk(RatingRepository(jdbi))
    private val arkLevelService = mockk<ArkLevelService> {
        every { findByLevelIdFuzzy(any()) } returns null
    }
    private val redisCache = mockk<RedisCache>(relaxed = true)

    private val task = CopilotScoreRefreshTask(copilotRepo, ratingRepo, arkLevelService, redisCache)

    @Test
    fun `refreshHotScores updates all pages without skipping`() = runTest {
        val total = 2500
        jdbi.useHandle<Exception> {
            it.execute(
                """
                INSERT INTO copilot (stage_name, uploader_id, views, rating_level, rating_ratio, title, first_upload_time,
                                     upload_time, content, "delete")
                SELECT 'stage_' || i, 1, 0, 0, 0, 'title_' || i, now(), now(), '{}', FALSE
                FROM generate_series(1, ?) AS i
                """.trimIndent(),
                total,
            )
        }

        task.refreshHotScores()

        verify(exactly = 1) { ratingRepo.copilotRatingCountsSince(any(), null) }
        val updated = jdbi.withHandle<Long, Exception> { handle ->
            handle.createQuery("SELECT COUNT(*) FROM copilot WHERE hot_score <> 0")
                .mapTo(Long::class.java)
                .one()
        }
        assertEquals(total.toLong(), updated, "每页作业都应被刷新，不允许跳页")
    }

    @Test
    fun topAndFullRefreshAgreeOnDislikesAndClosedStagesAndSkipUnchangedScores() = runTest {
        val yesterday = LocalDateTime.now().minusDays(1)
        val level = ArkLevel(isOpen = false, closeTime = yesterday.minusDays(1))
        every { arkLevelService.findByLevelIdFuzzy("closed") } returns level
        val script = CopilotEntity(stageName = "closed", views = 100, firstUploadTime = yesterday, uploadTime = yesterday)
        val beforeClose = copilotRepo.insertEntity(script.copy(firstUploadTime = yesterday.minusDays(2))).copilotId
        val afterClose = copilotRepo.insertEntity(script.copy()).copilotId
        val keys = listOf(beforeClose.toString())
        every { redisCache.getZSetReverse("rate:hot:copilotIds", 0, 99) } returns keys
        repeat(4) {
            ratingRepo.insertEntity(RatingEntity(0, RatingTarget.COPILOT, keys.single(), "v$it", RatingType.DISLIKE, yesterday))
        }

        task.refreshTop100HotScores()
        verify(exactly = 1) { ratingRepo.copilotRatingCountsSince(any(), keys) }
        val penalized = (ln(2.0) + 0.002 + 6.0 / ln(2.0) / 5) / 100
        assertEquals(penalized, copilotRepo.findById(beforeClose)!!.hotScore, 1e-12)
        assertEquals(0.0, copilotRepo.findById(afterClose)!!.hotScore)

        task.refreshHotScores()
        assertEquals(ln(10.0) + 0.01 + 6.0 / ln(2.0), copilotRepo.findById(afterClose)!!.hotScore, 1e-12)
        verify(exactly = 1) { copilotRepo.batchUpdateHotScores(match { beforeClose in it }) }
        verify(exactly = 1) { redisCache.removeCache("rate:hot:copilotIds") }
    }
}
