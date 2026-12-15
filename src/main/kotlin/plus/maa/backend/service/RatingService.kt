package plus.maa.backend.service

import org.springframework.stereotype.Service
import plus.maa.backend.repository.entity.Rating
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.repository.ktorm.RatingRepository
import plus.maa.backend.service.model.RatingType
import java.time.LocalDateTime

@Service
class RatingService(private val ratingRepository: RatingRepository) {
    /** 返回变更前后的评分；未变化时两者为同一对象。 */
    fun rate(keyType: Rating.KeyType, key: String, raterId: String, ratingType: RatingType): Pair<RatingEntity, RatingEntity> {
        val rating = ratingRepository.findByTypeAndKeyAndUserId(
            keyType,
            key,
            raterId,
        ) ?: ratingRepository.insertOrGet(
            RatingEntity(
                type = keyType,
                key = key,
                userId = raterId,
                rating = RatingType.NONE,
                rateTime = LocalDateTime.now(),
            ),
        )

        if (ratingType == rating.rating) return rating to rating

        val prevRating = rating.rating
        rating.rating = ratingType
        rating.rateTime = LocalDateTime.now()
        ratingRepository.updateEntity(rating)

        val prevEntity = RatingEntity(
            id = rating.id,
            type = rating.type,
            key = rating.key,
            userId = rating.userId,
            rating = prevRating,
            rateTime = rating.rateTime,
        )

        return prevEntity to rating
    }

    /** 依次返回点赞数和点踩数的增量。 */
    fun calcLikeChange(ratingChange: Pair<RatingEntity, RatingEntity>): Pair<Long, Long> {
        val (prev, next) = ratingChange
        val likeCountChange = next.rating.countLike() - prev.rating.countLike()
        val dislikeCountChange = next.rating.countDislike() - prev.rating.countDislike()
        return likeCountChange to dislikeCountChange
    }

    fun rateComment(commentId: Long, raterId: String, ratingType: RatingType): Pair<RatingEntity, RatingEntity> =
        rate(Rating.KeyType.COMMENT, commentId.toString(), raterId, ratingType)

    fun rateCopilot(copilotId: Long, raterId: String, ratingType: RatingType): Pair<RatingEntity, RatingEntity> =
        rate(Rating.KeyType.COPILOT, copilotId.toString(), raterId, ratingType)

    fun findPersonalRatingOfCopilot(raterId: String, copilotId: Long): RatingEntity? =
        ratingRepository.findByTypeAndKeyAndUserId(Rating.KeyType.COPILOT, copilotId.toString(), raterId)
}
