package plus.maa.backend.controller.request.copilot

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import kotlinx.serialization.Serializable
import plus.maa.backend.config.validation.RatingType

@Serializable
data class CopilotRatingReq(
    @field:NotNull(message = "评分作业id不能为空")
    val id: Long,
    @field:NotBlank(message = "评分不能为空")
    @RatingType
    val rating: String,
)
