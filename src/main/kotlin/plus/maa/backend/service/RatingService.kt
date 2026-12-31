package plus.maa.backend.service

import plus.maa.backend.repository.RatingRepository
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.repository.entity.RatingTarget
import plus.maa.backend.service.model.RatingType

class RatingService(private val ratingRepository: RatingRepository) {
    fun rateComment(commentId: Long, raterId: String, ratingType: RatingType): Boolean =
        ratingRepository.rate(RatingTarget.COMMENT, commentId, raterId, ratingType)

    fun rateCopilot(copilotId: Long, raterId: String, ratingType: RatingType): Boolean =
        ratingRepository.rate(RatingTarget.COPILOT, copilotId, raterId, ratingType)

    fun findPersonalRatingOfCopilot(raterId: String, copilotId: Long): RatingEntity? =
        ratingRepository.findByTypeAndKeyAndUserId(RatingTarget.COPILOT, copilotId.toString(), raterId)

    fun findPersonalRatingsOfComments(raterId: String, commentIds: List<Long>): Map<Long, RatingType> =
        ratingRepository.findCommentRatings(raterId, commentIds)
}
