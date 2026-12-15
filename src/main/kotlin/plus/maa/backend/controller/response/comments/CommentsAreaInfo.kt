package plus.maa.backend.controller.response.comments

import kotlinx.serialization.Serializable

@Serializable
data class CommentsAreaInfo(
    val hasNext: Boolean,
    /** 总页数，不是当前页码。 */
    val page: Int,
    /** 主评论总数，不计回复。 */
    val total: Long,
    val data: List<CommentsInfo>,
)
