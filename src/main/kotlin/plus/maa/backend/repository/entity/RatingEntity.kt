package plus.maa.backend.repository.entity

import kotlinx.serialization.Transient
import plus.maa.backend.service.model.RatingType
import java.time.LocalDateTime

enum class RatingTarget { COPILOT, COMMENT }

data class RatingEntity(
    var id: Long = 0,
    var type: RatingTarget,
    var key: String,
    var userId: String,
    var rating: RatingType,
    var rateTime: LocalDateTime,
) {
    /** 非数据库加载的实体没有快照，更新时写入全部非主键列。 */
    @Transient
    internal var snapshot: RatingEntity? = null
        private set

    internal fun attachSnapshot(): RatingEntity {
        snapshot = copy()
        return this
    }

    internal fun refreshSnapshot() {
        snapshot = copy()
    }

    internal fun dirtyColumns(): List<String> {
        val snap = snapshot ?: return listOf("type", "key", "user_id", "rating", "rate_time")
        return buildList {
            if (type != snap.type) add("type")
            if (key != snap.key) add("key")
            if (userId != snap.userId) add("user_id")
            if (rating != snap.rating) add("rating")
            if (rateTime != snap.rateTime) add("rate_time")
        }
    }
}
