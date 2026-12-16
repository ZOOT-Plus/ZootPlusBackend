package plus.maa.backend.controller.request.comments

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import kotlinx.serialization.Serializable
import plus.maa.backend.service.model.CommentStatus

@Serializable
data class CommentsAddDTO(
    @field:Schema(description = "作业作者最多可写 500 字，其他用户最多 150 字。")
    @field:Size(min = 1, max = 500, message = "评论内容不可超过500字，请删减")
    @field:NotBlank(message = "请填写评论内容")
    val message: String,
    @field:Schema(description = "评论所属的作业 ID")
    val copilotId: Long,
    @field:Schema(description = "直接回复的评论 ID，发表主评论时省略。")
    val fromCommentId: Long? = null,
    @field:Schema(description = "收到回复时是否接收邮件通知。")
    val notification: Boolean = true,
    @field:Schema(description = "此字段不生效，是否允许评论由作业设置决定。")
    val commentStatus: CommentStatus = CommentStatus.ENABLED,
)
