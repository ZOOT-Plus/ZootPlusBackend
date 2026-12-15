package plus.maa.backend.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.Rating
import plus.maa.backend.repository.ktorm.RatingRepository
import plus.maa.backend.service.model.RatingType

class RatingServiceTest : TestDbSupport() {
    private val ratingRepository = RatingRepository(jdbi)
    private val service = RatingService(ratingRepository)

    @Test
    fun ratingChangesReuseOneRowAndReturnTheCorrectCountDeltas() {
        fun rate(value: RatingType) = service.rateCopilot(100, "user", value)
        assertNull(service.findPersonalRatingOfCopilot("user", 100))

        val first = rate(RatingType.LIKE)
        assertEquals(RatingType.NONE, first.first.rating)
        assertEquals(1L to 0L, service.calcLikeChange(first))
        assertEquals(RatingType.LIKE, service.findPersonalRatingOfCopilot("user", 100)!!.rating)

        val repeated = rate(RatingType.LIKE)
        assertEquals(repeated.first, repeated.second)
        assertEquals(0L to 0L, service.calcLikeChange(repeated))

        val changed = rate(RatingType.DISLIKE)
        assertEquals(-1L to 1L, service.calcLikeChange(changed))
        assertEquals(first.second.id, changed.second.id)
        assertEquals(RatingType.DISLIKE, service.findPersonalRatingOfCopilot("user", 100)!!.rating)
        assertEquals(1L, ratingRepository.count())
    }

    @Test
    fun rateCommentAndCopilotUseDistinctTriples() {
        service.rateComment(100L, "user-1", RatingType.LIKE)
        service.rateCopilot(100L, "user-1", RatingType.DISLIKE)

        assertEquals(2L, ratingRepository.count())
        val comment = ratingRepository.findByTypeAndKeyAndUserId(Rating.KeyType.COMMENT, "100", "user-1")!!
        val copilot = ratingRepository.findByTypeAndKeyAndUserId(Rating.KeyType.COPILOT, "100", "user-1")!!
        assertEquals(RatingType.LIKE, comment.rating)
        assertEquals(RatingType.DISLIKE, copilot.rating)
        assertNotEquals(comment.id, copilot.id)
    }
}
