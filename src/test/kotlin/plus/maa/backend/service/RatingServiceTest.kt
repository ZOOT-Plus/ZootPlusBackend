package plus.maa.backend.service

import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.controller.request.comments.CommentsRatingDTO
import plus.maa.backend.controller.request.comments.CommentsToppingDTO
import plus.maa.backend.repository.CommentsAreaRepository
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.RatingRepository
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.CommentsAreaEntity
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.RatingTarget
import plus.maa.backend.service.model.RatingType
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class RatingServiceTest : TestDbSupport() {
    private val copilots = CopilotRepository(jdbi)
    private val ratingRepository = RatingRepository(jdbi)
    private val service = RatingService(ratingRepository)

    @BeforeEach
    fun insertCopilot() {
        copilots.insertEntity(CopilotEntity(copilotId = 100, uploaderId = 9))
    }

    @Test
    fun repeatedVotesReuseOneRowAndOnlyChangesAffectTheCounts() {
        fun rate(value: RatingType) = service.rateCopilot(100, "user", value)
        assertNull(service.findPersonalRatingOfCopilot("user", 100))

        assertTrue(rate(RatingType.LIKE))
        val first = service.findPersonalRatingOfCopilot("user", 100)!!
        assertEquals(RatingType.LIKE, first.rating)
        assertFalse(rate(RatingType.LIKE))
        assertEquals(first, service.findPersonalRatingOfCopilot("user", 100))

        assertTrue(rate(RatingType.DISLIKE))
        val changed = service.findPersonalRatingOfCopilot("user", 100)!!
        assertEquals(first.id, changed.id)
        assertEquals(RatingType.DISLIKE, changed.rating)
        val disliked = copilots.findById(100L)!!
        assertEquals(0L, disliked.likeCount)
        assertEquals(1L, disliked.dislikeCount)
        assertEquals(1L, ratingRepository.count())

        assertTrue(rate(RatingType.NONE))
        val cleared = copilots.findById(100L)!!
        assertEquals(0L, cleared.dislikeCount)
        assertEquals(0, cleared.ratingLevel)
        assertEquals(0.0, cleared.ratingRatio)
    }

    @Test
    fun concurrentRatingsCountEachVoterOnce() {
        val requests = List(64) { index ->
            val voter = index / 2
            val vote = if (voter % 4 == 0) RatingType.DISLIKE else RatingType.LIKE
            Callable { service.rateCopilot(100, voter.toString(), vote) }
        }
        Executors.newFixedThreadPool(8).use { pool ->
            assertEquals(32, pool.invokeAll(requests).count { it.get() })
        }
        val result = copilots.findById(100L)!!
        assertEquals(24L, result.likeCount)
        assertEquals(8L, result.dislikeCount)
        assertEquals(0.8, result.ratingRatio)
        assertEquals(8, result.ratingLevel)
    }

    @Test
    fun ratingInFlightDoesNotRestoreADeletedCommentOrUndoItsSettings() {
        val comments = CommentsAreaRepository(jdbi)
        val id = comments.insertEntity(CommentsAreaEntity(copilotId = 100, uploaderId = 7)).id
        val ratings = spyk(service)
        val area = CommentsAreaService(comments, ratings, copilots, mockk(), mockk(), mockk(), LocalCaches())
        every { ratings.rateComment(any(), any(), any()) } answers {
            area.topping(9, CommentsToppingDTO(id))
            area.notificationStatus(7, id, true)
            area.deleteComments(7, id)
            callOriginal()
        }
        area.rates("user", CommentsRatingDTO(id, "Like"))
        val updated = comments.findById(id)!!
        assertEquals(true, updated.delete)
        assertEquals(true, updated.notification)
        assertEquals(true, updated.topping)
        assertEquals(1L, updated.likeCount)
    }

    @Test
    fun rateCommentAndCopilotUseDistinctTriples() {
        CommentsAreaRepository(jdbi).insertEntity(CommentsAreaEntity(id = 100, copilotId = 100))
        service.rateComment(100L, "user-1", RatingType.LIKE)
        service.rateCopilot(100L, "user-1", RatingType.DISLIKE)

        assertEquals(2L, ratingRepository.count())
        val comment = ratingRepository.findByTypeAndKeyAndUserId(RatingTarget.COMMENT, "100", "user-1")!!
        val copilot = ratingRepository.findByTypeAndKeyAndUserId(RatingTarget.COPILOT, "100", "user-1")!!
        assertEquals(RatingType.LIKE, comment.rating)
        assertEquals(RatingType.DISLIKE, copilot.rating)
        assertNotEquals(comment.id, copilot.id)
        assertEquals(mapOf(100L to RatingType.LIKE), service.findPersonalRatingsOfComments("user-1", listOf(100L, 101L)))
        assertTrue(service.findPersonalRatingsOfComments("user-1", emptyList()).isEmpty())
    }
}
