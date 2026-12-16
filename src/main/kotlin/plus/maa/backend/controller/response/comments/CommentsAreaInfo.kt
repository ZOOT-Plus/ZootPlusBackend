package plus.maa.backend.controller.response.comments

import io.swagger.v3.oas.annotations.media.Schema
import kotlinx.serialization.Serializable

@Serializable
data class CommentsAreaInfo(
    val hasNext: Boolean,
    @field:Schema(description = "总页数，不是当前页码。")
    val page: Int,
    @field:Schema(description = "主评论总数，不计回复。")
    val total: Long,
    val data: List<CommentsInfo>,
)
