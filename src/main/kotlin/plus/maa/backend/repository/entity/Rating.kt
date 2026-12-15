package plus.maa.backend.repository.entity

import plus.maa.backend.service.model.RatingType
import java.time.LocalDateTime

/** 同一用户对同一类型的同一对象只能有一条评级。 */
data class Rating(
    val id: String? = null,
    val type: KeyType,
    /** 被评级对象的 ID，由 type 区分作业和评论。 */
    val key: String,
    val userId: String,
    var rating: RatingType,
    var rateTime: LocalDateTime,
) {
    enum class KeyType {
        COPILOT,
        COMMENT,
    }
}
