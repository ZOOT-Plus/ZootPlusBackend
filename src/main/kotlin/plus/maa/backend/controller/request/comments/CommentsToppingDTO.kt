package plus.maa.backend.controller.request.comments

import jakarta.validation.constraints.NotNull
import kotlinx.serialization.Serializable

@Serializable
data class CommentsToppingDTO(
    @field:NotNull(message = "评论id不可为空")
    val commentId: Long,
    val topping: Boolean = true,
)
