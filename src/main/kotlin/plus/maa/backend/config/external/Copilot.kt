package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class Copilot(
    /** 赞踩总数不超过此值时标为“评分不足”。 */
    val minValueShowNotEnoughRating: Int = 50,
)
