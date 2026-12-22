package plus.maa.backend.task

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.repository.ktorm.RatingRepository
import plus.maa.backend.service.level.ArkLevelService

/** 数据量要跨过两次翻页，才能发现重复累加 offset 导致的跳页。 */
class CopilotScoreRefreshTaskTest : TestDbSupport() {
    private val copilotRepo = CopilotRepository(jdbi)
    private val ratingRepo = RatingRepository(jdbi)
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

        val updated = jdbi.withHandle<Long, Exception> { handle ->
            handle.createQuery("SELECT COUNT(*) FROM copilot WHERE hot_score <> 0")
                .mapTo(Long::class.java)
                .one()
        }
        assertEquals(total.toLong(), updated, "每页作业都应被刷新，不允许跳页")
    }
}
