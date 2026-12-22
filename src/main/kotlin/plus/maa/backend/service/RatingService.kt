package plus.maa.backend.service

import plus.maa.backend.repository.entity.Rating
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.repository.ktorm.RatingRepository
import plus.maa.backend.service.model.RatingType

class RatingService(private val ratingRepository: RatingRepository) {
    fun rateComment(commentId: Long, raterId: String, ratingType: RatingType): Boolean =
        ratingRepository.rate(Rating.KeyType.COMMENT, commentId, raterId, ratingType)

    fun rateCopilot(copilotId: Long, raterId: String, ratingType: RatingType): Boolean =
        ratingRepository.rate(Rating.KeyType.COPILOT, copilotId, raterId, ratingType)

    fun findPersonalRatingOfCopilot(raterId: String, copilotId: Long): RatingEntity? =
        ratingRepository.findByTypeAndKeyAndUserId(Rating.KeyType.COPILOT, copilotId.toString(), raterId)
}
