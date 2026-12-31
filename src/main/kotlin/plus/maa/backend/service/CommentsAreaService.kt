package plus.maa.backend.service

import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.Page
import plus.maa.backend.common.PageRequest
import plus.maa.backend.controller.request.comments.CommentsAddDTO
import plus.maa.backend.controller.request.comments.CommentsQueriesDTO
import plus.maa.backend.controller.request.comments.CommentsRatingDTO
import plus.maa.backend.controller.request.comments.CommentsToppingDTO
import plus.maa.backend.controller.response.comments.CommentsAreaInfo
import plus.maa.backend.controller.response.comments.CommentsInfo
import plus.maa.backend.controller.response.comments.SubCommentsInfo
import plus.maa.backend.repository.CommentsAreaRepository
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.entity.CommentsAreaEntity
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.RatingType
import plus.maa.backend.service.sensitiveword.SensitiveWordService
import java.time.LocalDateTime

class CommentsAreaService(
    private val commentsAreaRepository: CommentsAreaRepository,
    private val ratingService: RatingService,
    private val copilotRepository: CopilotRepository,
    private val userService: UserService,
    private val emailService: EmailService,
    private val sensitiveWordService: SensitiveWordService,
    private val caches: LocalCaches,
) {
    fun addComments(userId: Long, commentsAddDTO: CommentsAddDTO) {
        sensitiveWordService.validate(commentsAddDTO.message)
        val copilotId = commentsAddDTO.copilotId
        val copilot = copilotRepository.findById(copilotId)
            ?: throw MaaResultException(MaaStatusCode.COPILOT_NOT_FOUND)

        if (copilot.commentStatus == CommentStatus.DISABLED && userId != copilot.uploaderId) {
            throw MaaResultException(MaaStatusCode.COMMENTS_DISABLED)
        }

        if (userId != copilot.uploaderId && commentsAddDTO.message.length > 150) {
            throw MaaResultException(MaaStatusCode.COMMENT_TOO_LONG)
        }

        val parentCommentId = commentsAddDTO.fromCommentId
        val parentComment = parentCommentId?.let { id -> requireCommentsAreaById(id, "回复的评论不存在") }

        notifyRelatedUser(userId, commentsAddDTO.message, copilot, parentComment)

        val comment = CommentsAreaEntity(
            copilotId = copilotId,
            uploaderId = userId,
            fromCommentId = parentComment?.id,
            mainCommentId = parentComment?.run { mainCommentId ?: id },
            message = commentsAddDTO.message,
            notification = commentsAddDTO.notification,
            uploadTime = LocalDateTime.now(),
            likeCount = 0L,
            dislikeCount = 0L,
            topping = false,
            delete = false,
            deleteTime = null,
        )
        commentsAreaRepository.insertEntity(comment)
        caches.commentCounts.invalidate(copilotId)
    }

    private fun notifyRelatedUser(replierId: Long, message: String, copilot: CopilotEntity, parentComment: CommentsAreaEntity?) {
        if (parentComment?.notification == false) return
        val receiverId = parentComment?.uploaderId ?: copilot.uploaderId
        if (receiverId == replierId) return

        val userMap = userService.usersById(listOf(receiverId, replierId))
        val receiver = userMap[receiverId] ?: return

        val targetMsg = parentComment?.message ?: copilot.title
        emailService.sendCommentNotification(
            receiver.email,
            receiver.userName,
            targetMsg,
            userMap[replierId]?.userName ?: "未知用户:(",
            message,
            "?op=${copilot.copilotId}",
        )
    }

    fun deleteComments(userId: Long, commentsId: Long) {
        val commentsArea = requireCommentsAreaById(commentsId)
        val copilot = copilotRepository.findById(commentsArea.copilotId)
        if (userId != copilot?.uploaderId && userId != commentsArea.uploaderId) {
            throw MaaResultException(MaaStatusCode.COMMENT_DELETE_DENIED)
        }

        val now = LocalDateTime.now()
        if (commentsArea.mainCommentId == null) {
            commentsAreaRepository.softDeleteByMainCommentId(commentsId, now)
        }
        commentsAreaRepository.softDelete(commentsId, now)
        caches.commentCounts.invalidate(commentsArea.copilotId)
    }

    fun rates(userId: String, commentsRatingDTO: CommentsRatingDTO) {
        val commentId = commentsRatingDTO.commentId
        requireCommentsAreaById(commentId)
        ratingService.rateComment(commentId, userId, RatingType.fromRatingType(commentsRatingDTO.rating))
    }

    fun topping(userId: Long, commentsToppingDTO: CommentsToppingDTO) {
        val commentsArea = requireCommentsAreaById(commentsToppingDTO.commentId)
        val copilot = copilotRepository.findById(commentsArea.copilotId)
        if (userId != copilot?.uploaderId) throw MaaResultException(MaaStatusCode.COMMENT_PIN_DENIED)

        commentsAreaRepository.updateTopping(commentsArea.id, commentsToppingDTO.topping)
    }

    fun queriesCommentsArea(raterId: String, request: CommentsQueriesDTO): CommentsAreaInfo {
        val page = PageRequest(request.page.coerceAtLeast(1) - 1, if (request.limit > 0) request.limit else 10)

        val mainCommentsPage = if (request.justSeeId != null) {
            val comment = commentsAreaRepository.findById(request.justSeeId)?.takeIf {
                !it.delete && it.copilotId == request.copilotId && it.mainCommentId == null
            }
            val items = listOfNotNull(comment)
            Page(items, items.size.toLong(), page)
        } else {
            commentsAreaRepository.findByCopilotIdAndDeleteAndMainCommentIdExists(
                request.copilotId,
                delete = false,
                exists = false,
                request = page,
            )
        }

        val mainIds = mainCommentsPage.map { it.id }
        val subCommentsList = commentsAreaRepository.findByMainCommentId(mainIds).onEach {
            // 保留已删除回复的位置，不返回原文。
            if (it.delete) it.message = ""
        }

        val subCommentGroups = subCommentsList.groupBy { it.mainCommentId }
        val names = userService.userNames(mainCommentsPage.map { it.uploaderId } + subCommentsList.map { it.uploaderId })
        val visibleIds = mainIds + subCommentsList.mapNotNull { if (it.delete) null else it.id }
        val ratings = ratingService.findPersonalRatingsOfComments(raterId, visibleIds)
        fun ratingType(id: Long) = (ratings[id] ?: RatingType.NONE).display
        val commentsInfos = mainCommentsPage.map { mainComment ->
            val subCommentsInfos = subCommentGroups[mainComment.id].orEmpty().map { c ->
                buildSubCommentsInfo(c, names[c.uploaderId] ?: UNKNOWN_USER_NAME, ratingType(c.id))
            }
            buildMainCommentsInfo(
                mainComment,
                names[mainComment.uploaderId] ?: UNKNOWN_USER_NAME,
                ratingType(mainComment.id),
                subCommentsInfos,
            )
        }

        return CommentsAreaInfo(
            hasNext = mainCommentsPage.hasNext,
            page = mainCommentsPage.totalPages,
            total = mainCommentsPage.total,
            data = commentsInfos,
        )
    }

    private fun buildSubCommentsInfo(c: CommentsAreaEntity, userName: String, ratingType: Int) = SubCommentsInfo(
        commentId = c.id,
        uploader = userName,
        uploaderId = c.uploaderId.toString(),
        message = c.message,
        uploadTime = c.uploadTime,
        like = c.likeCount,
        dislike = c.dislikeCount,
        ratingType = ratingType,
        fromCommentId = c.fromCommentId!!,
        mainCommentId = c.mainCommentId!!,
        deleted = c.delete,
    )

    private fun buildMainCommentsInfo(c: CommentsAreaEntity, userName: String, ratingType: Int, subList: List<SubCommentsInfo>) =
        CommentsInfo(
            commentId = c.id,
            uploader = userName,
            uploaderId = c.uploaderId.toString(),
            message = c.message,
            uploadTime = c.uploadTime,
            like = c.likeCount,
            dislike = c.dislikeCount,
            ratingType = ratingType,
            topping = c.topping,
            subCommentsInfos = subList,
        )

    fun notificationStatus(userId: Long, id: Long, status: Boolean) {
        val commentsArea = requireCommentsAreaById(id)
        if (userId != commentsArea.uploaderId) throw MaaResultException(MaaStatusCode.COMMENT_EDIT_DENIED)
        commentsAreaRepository.updateNotification(id, status)
    }

    private fun requireCommentsAreaById(commentsId: Long, message: String? = MaaStatusCode.COMMENT_NOT_FOUND.message): CommentsAreaEntity =
        commentsAreaRepository.findById(commentsId)?.takeIf { !it.delete }
            ?: throw MaaResultException(MaaStatusCode.COMMENT_NOT_FOUND, message)
}
