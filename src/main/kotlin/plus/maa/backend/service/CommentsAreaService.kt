package plus.maa.backend.service

import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import plus.maa.backend.common.extensions.requireNotNull
import plus.maa.backend.controller.request.comments.CommentsAddDTO
import plus.maa.backend.controller.request.comments.CommentsQueriesDTO
import plus.maa.backend.controller.request.comments.CommentsRatingDTO
import plus.maa.backend.controller.request.comments.CommentsToppingDTO
import plus.maa.backend.controller.response.MaaResultException
import plus.maa.backend.controller.response.comments.CommentsAreaInfo
import plus.maa.backend.controller.response.comments.CommentsInfo
import plus.maa.backend.controller.response.comments.SubCommentsInfo
import plus.maa.backend.repository.entity.CommentsAreaEntity
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.MaaUser
import plus.maa.backend.repository.entity.toMaaUser
import plus.maa.backend.repository.ktorm.CommentsAreaRepository
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.RatingType
import plus.maa.backend.service.sensitiveword.SensitiveWordService
import java.time.LocalDateTime
import plus.maa.backend.cache.InternalComposeCache as Cache

@Service
class CommentsAreaService(
    private val commentsAreaRepository: CommentsAreaRepository,
    private val ratingService: RatingService,
    private val copilotRepository: CopilotRepository,
    private val userService: UserService,
    private val emailService: EmailService,
    private val sensitiveWordService: SensitiveWordService,
) {
    fun addComments(userId: Long, commentsAddDTO: CommentsAddDTO) {
        sensitiveWordService.validate(commentsAddDTO.message)
        val copilotId = commentsAddDTO.copilotId
        val copilot = copilotRepository.findByCopilotId(copilotId).requireNotNull { "作业不存在" }

        if (copilot.commentStatus == CommentStatus.DISABLED && userId != copilot.uploaderId) {
            throw MaaResultException("评论区已被禁用")
        }

        if (userId != copilot.uploaderId) {
            require(commentsAddDTO.message.length <= 150) { "评论内容不可超过150字，请删减" }
        }

        val parentCommentId = commentsAddDTO.fromCommentId
        val parentComment = parentCommentId?.let { id -> requireCommentsAreaById(id) { "回复的评论不存在" } }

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
        Cache.invalidateCommentCountById(copilotId)
    }

    private fun notifyRelatedUser(replierId: Long, message: String, copilot: CopilotEntity, parentComment: CommentsAreaEntity?) {
        if (parentComment?.notification == false) return
        val receiverId = parentComment?.uploaderId ?: copilot.uploaderId
        if (receiverId == replierId) return

        val userMap = userService.findByUsersId(listOf(receiverId, replierId))
        val receiver = userMap[receiverId] ?: return
        val replier = userMap.getOrDefault(replierId)

        val targetMsg = parentComment?.message ?: copilot.title
        emailService.sendCommentNotification(
            receiver.email,
            receiver.userName,
            targetMsg,
            replier.userName,
            message,
            "?op=${copilot.copilotId}",
        )
    }

    fun deleteComments(userId: Long, commentsId: Long) {
        val commentsArea = requireCommentsAreaById(commentsId)
        val copilot = copilotRepository.findByCopilotId(commentsArea.copilotId)
        require(userId == copilot?.uploaderId || userId == commentsArea.uploaderId) { "您无法删除不属于您的评论" }

        val now = LocalDateTime.now()
        commentsArea.delete = true
        commentsArea.deleteTime = now
        if (commentsArea.mainCommentId == null) {
            commentsAreaRepository.softDeleteByMainCommentId(commentsId, now)
        }
        commentsAreaRepository.updateEntity(commentsArea)
        Cache.invalidateCommentCountById(commentsArea.copilotId)
    }

    fun rates(userId: String, commentsRatingDTO: CommentsRatingDTO) {
        val commentId = commentsRatingDTO.commentId
        val commentsArea = requireCommentsAreaById(commentId)

        val ratingChange = ratingService.rateComment(
            commentId,
            userId,
            RatingType.fromRatingType(commentsRatingDTO.rating),
        )
        val (likeCountChange, dislikeCountChange) = ratingService.calcLikeChange(ratingChange)

        // 计数允许并发误差，但不能为负。
        commentsArea.likeCount = (commentsArea.likeCount + likeCountChange).coerceAtLeast(0)
        commentsArea.dislikeCount = (commentsArea.dislikeCount + dislikeCountChange).coerceAtLeast(0)

        commentsAreaRepository.updateEntity(commentsArea)
    }

    fun topping(userId: Long, commentsToppingDTO: CommentsToppingDTO) {
        val commentsArea = requireCommentsAreaById(commentsToppingDTO.commentId)
        val copilot = copilotRepository.findByCopilotId(commentsArea.copilotId)
        require(userId == copilot?.uploaderId) { "只有作者才能置顶评论" }

        commentsArea.topping = commentsToppingDTO.topping
        commentsAreaRepository.updateEntity(commentsArea)
    }

    fun queriesCommentsArea(request: CommentsQueriesDTO): CommentsAreaInfo {
        val page = (request.page - 1).coerceAtLeast(0)
        val limit = if (request.limit > 0) request.limit else 10
        val pageable: Pageable = PageRequest.of(page, limit)

        val mainCommentsPage = if (request.justSeeId != null) {
            val comment = commentsAreaRepository.findById(request.justSeeId)
            if (comment != null && !comment.delete && comment.copilotId == request.copilotId && comment.mainCommentId == null) {
                org.springframework.data.domain.PageImpl(listOf(comment), pageable, 1)
            } else {
                org.springframework.data.domain.PageImpl(emptyList<CommentsAreaEntity>(), pageable, 0)
            }
        } else {
            commentsAreaRepository.findByCopilotIdAndDeleteAndMainCommentIdExists(
                request.copilotId,
                delete = false,
                exists = false,
                pageable = pageable,
            )
        }

        val mainCommentIds = mainCommentsPage.content.mapNotNull { it.id }
        val subCommentsList = if (mainCommentIds.isNotEmpty()) {
            commentsAreaRepository.findByMainCommentId(mainCommentIds).onEach {
                // 保留已删除回复的位置，不返回原文。
                if (it.delete) it.message = ""
            }
        } else {
            emptyList()
        }

        val subCommentGroups = subCommentsList.groupBy { it.mainCommentId }
        val userFetcher = { id: Long ->
            userService.findByUserIdOrDefaultInCache(id).toMaaUser()
        }
        val commentsInfos = mainCommentsPage.content.map { mainComment ->
            val subCommentsInfos = (subCommentGroups[mainComment.id] ?: emptyList()).map { c ->
                buildSubCommentsInfo(c, userFetcher(c.uploaderId))
            }
            buildMainCommentsInfo(mainComment, userFetcher(mainComment.uploaderId), subCommentsInfos)
        }

        return CommentsAreaInfo(
            hasNext = mainCommentsPage.hasNext(),
            page = mainCommentsPage.totalPages,
            total = mainCommentsPage.totalElements,
            data = commentsInfos,
        )
    }

    private fun buildSubCommentsInfo(c: CommentsAreaEntity, user: MaaUser) = SubCommentsInfo(
        commentId = c.id,
        uploader = user.userName,
        uploaderId = c.uploaderId.toString(),
        message = c.message,
        uploadTime = c.uploadTime,
        like = c.likeCount,
        dislike = c.dislikeCount,
        fromCommentId = c.fromCommentId!!,
        mainCommentId = c.mainCommentId!!,
        deleted = c.delete,
    )

    private fun buildMainCommentsInfo(c: CommentsAreaEntity, user: MaaUser, subList: List<SubCommentsInfo>) = CommentsInfo(
        commentId = c.id,
        uploader = user.userName,
        uploaderId = c.uploaderId.toString(),
        message = c.message,
        uploadTime = c.uploadTime,
        like = c.likeCount,
        dislike = c.dislikeCount,
        topping = c.topping,
        subCommentsInfos = subList,
    )

    fun notificationStatus(userId: Long, id: Long, status: Boolean) {
        val commentsArea = requireCommentsAreaById(id)
        require(userId == commentsArea.uploaderId) { "您没有权限修改" }
        commentsArea.notification = status
        commentsAreaRepository.updateEntity(commentsArea)
    }

    private fun requireCommentsAreaById(commentsId: Long, lazyMessage: () -> Any = { "评论不存在" }): CommentsAreaEntity =
        commentsAreaRepository.findById(commentsId)?.takeIf { !it.delete }.requireNotNull(lazyMessage)
}
