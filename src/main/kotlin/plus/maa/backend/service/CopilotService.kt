package plus.maa.backend.service

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.cache.transfer.CopilotInnerCacheInfo
import plus.maa.backend.common.Constants.COPILOT_VIEW_KEY
import plus.maa.backend.common.Constants.ME
import plus.maa.backend.common.Constants.VISITED_FLAG
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.extensions.blankAsNull
import plus.maa.backend.common.extensions.removeQuotes
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.controller.request.copilot.CopilotCUDRequest
import plus.maa.backend.controller.request.copilot.CopilotContentDTO
import plus.maa.backend.controller.request.copilot.CopilotQueriesRequest
import plus.maa.backend.controller.request.copilot.CopilotRatingReq
import plus.maa.backend.controller.request.copilot.PrtsCUDRequest
import plus.maa.backend.controller.request.copilot.PrtsDTO
import plus.maa.backend.controller.request.copilot.VideoCUDRequest
import plus.maa.backend.controller.request.copilot.VideoDTO
import plus.maa.backend.controller.response.copilot.CopilotInfo
import plus.maa.backend.controller.response.copilot.CopilotPageInfo
import plus.maa.backend.repository.CommentsAreaRepository
import plus.maa.backend.repository.CopilotQueryRequest
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.entity.Copilot
import plus.maa.backend.repository.entity.Copilot.OperationGroup
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType
import plus.maa.backend.service.model.RatingType
import plus.maa.backend.service.sensitiveword.SensitiveWordService
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executor
import kotlin.math.ln
import kotlin.math.max
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class CopilotService(
    private val copilotRepository: CopilotRepository,
    private val ratingService: RatingService,
    private val json: Json,
    private val levelService: ArkLevelService,
    private val redisCache: RedisCache,
    private val userService: UserService,
    private val caches: LocalCaches,
    private val commentsAreaRepository: CommentsAreaRepository,
    private val properties: MaaCopilotProperties,
    private val sensitiveWordService: SensitiveWordService,
    private val siteMessageService: SiteMessageService,
    private val background: Executor,
) {
    private val log = KotlinLogging.logger { }

    private fun CopilotCUDRequest.parseContent(): CopilotContentDTO = try {
        when (this) {
            is PrtsCUDRequest -> json.decodeFromString<PrtsDTO>(content)
            is VideoCUDRequest -> json.decodeFromString<VideoDTO>(content)
        }
    } catch (e: IllegalArgumentException) {
        throw MaaResultException(MaaStatusCode.COPILOT_PARSE_FAILED, cause = e)
    }.apply {
        sensitiveWordService.validate(doc)
        groups?.forEach { group: Copilot.Groups ->
            group.opers?.forEach { oper: OperationGroup ->
                oper.name = oper.name?.removeQuotes()
            }
        }
        opers?.forEach { operator: Copilot.Operators ->
            operator.name = operator.name.removeQuotes()
        }
        if (this is PrtsDTO) {
            actions?.forEach { action: Copilot.Action ->
                action.name = action.name?.removeQuotes()
            }
        }
        levelService.findByLevelIdFuzzy(stageName)?.stageId?.let {
            stageName = it
        }
    }

    private fun CopilotCUDRequest.copilotType(): CopilotType = when (this) {
        is PrtsCUDRequest -> CopilotType.PRTS
        is VideoCUDRequest -> CopilotType.VIDEO
    }

    private fun extractVideoUrl(content: String): String? = runCatching {
        json.parseToJsonElement(content).jsonObject["video_url"]?.jsonPrimitive?.content
    }.getOrNull()

    fun upload(loginUserId: Long, request: CopilotCUDRequest): Long {
        val dto = request.parseContent()
        val now = LocalDateTime.now()

        val entity = CopilotEntity(
            type = request.copilotType(),
            stageName = dto.stageName,
            uploaderId = loginUserId,
            views = 0L,
            ratingLevel = 0,
            ratingRatio = 0.0,
            likeCount = 0L,
            dislikeCount = 0L,
            hotScore = 0.0,
            title = dto.doc?.title ?: "",
            details = dto.doc?.details,
            firstUploadTime = now,
            uploadTime = now,
            content = request.content,
            status = request.status ?: CopilotSetStatus.PUBLIC,
            commentStatus = CommentStatus.ENABLED,
            delete = false,
            deleteTime = null,
            notification = false,
        )
        copilotRepository.insertEntity(entity)
        val copilotId = entity.copilotId
        val opers = dto.opers
        if (!opers.isNullOrEmpty()) {
            copilotRepository.insertOperators(copilotId, opers.map { it.name })
        }
        if (entity.status == CopilotSetStatus.PUBLIC) {
            try {
                siteMessageService.notifyCopilotPublished(loginUserId, copilotId, entity.title)
            } catch (e: Exception) {
                log.error(e) { "创建作业发布站内信失败, copilotId: $copilotId" }
            }
        }
        return copilotId
    }

    fun delete(loginUserId: Long, copilotIdToDelete: Long?) {
        val id = requireEditableCopilot(loginUserId, copilotIdToDelete).copilotId
        copilotRepository.softDelete(id)
        deleteCacheWhenMatchCopilotId(id)
        caches.copilots.invalidate(id)
    }

    fun getCopilotById(userIdOrIpAddress: String, id: Long): CopilotInfo? {
        val result = caches.copilots.get(id) {
            copilotRepository.findNotDeletedCopilotId(id)?.run {
                CopilotInnerCacheInfo(this.copy())
            }
        }?.let {
            val copilot = it.info
            val userName = userService.userName(copilot.uploaderId)
            val commentsCount = caches.commentCounts.get(copilot.copilotId) { cid ->
                commentsAreaRepository.countByCopilotId(cid, false)
            }
            val personalRating = ratingService.findPersonalRatingOfCopilot(userIdOrIpAddress, id)
            copilot.format(
                personalRating,
                userName,
                commentsCount,
            ) to it.view
        }

        return result?.apply {
            val key = COPILOT_VIEW_KEY(id, userIdOrIpAddress)
            val visitResult = redisCache.setCacheIfAbsent(
                key,
                VISITED_FLAG,
                1.hours,
            )
            if (visitResult) {
                second.incrementAndGet()
                // 先更新本机计数，浏览量允许延迟落库。
                background.execute {
                    copilotRepository.incrViews(id)
                }
            }
        }?.run {
            first.copy(views = second.get())
        }
    }

    fun queriesCopilot(userId: Long?, request: CopilotQueriesRequest): CopilotPageInfo {
        val keyword = request.document?.trim()
        val orderBy = request.orderBy?.blankAsNull()
        val homeCache = if (orderBy != null &&
            request.page <= 3 &&
            keyword.isNullOrEmpty() &&
            request.levelKeyword.isNullOrBlank() &&
            request.uploaderId.isNullOrBlank() &&
            request.operator.isNullOrBlank() &&
            request.copilotIds.isNullOrEmpty() &&
            request.type == null &&
            !request.onlyFollowing
        ) {
            HOME_PAGE_CACHE_CONFIG[orderBy]?.let { "home:$orderBy:${request.hashCode()}" to it.seconds }
        } else {
            null
        }
        homeCache?.let { (key, _) -> redisCache.getCache<CopilotPageInfo>(key)?.let { return it } }

        val page = if (request.page > 0) request.page else 1
        val limit = if (request.limit > 0) request.limit else 10
        val levelKeyword = request.levelKeyword

        var inUserIds: List<Long>? = null

        val uploaderId = if (request.uploaderId == ME) {
            userId
        } else {
            request.uploaderId?.toLongOrNull()
        }
        uploaderId?.let {
            inUserIds = listOf(it)
        }

        val requestStatus = if (request.uploaderId == ME && userId != null) {
            request.status
        } else {
            CopilotSetStatus.PUBLIC
        }
        var stageNameKeyword: String? = null
        var stageNames: List<String>? = null
        if (levelKeyword != null) {
            val levelList = levelService.queryLevelInfosByKeyword(levelKeyword)
            if (levelList.isEmpty()) {
                stageNameKeyword = keyword
            } else {
                stageNames = levelList.map { level -> level.stageId }
            }
        }

        val (excludeOps, includeOps) = request.operator?.removeQuotes()?.split(",").orEmpty()
            .filterNot(String::isBlank)
            .partition { it.startsWith('~') }

        val (copilots, count) = copilotRepository.queryCopilots(
            CopilotQueryRequest(
                type = request.type,
                status = requestStatus,
                stageNameKeyword = stageNameKeyword,
                stageNames = stageNames,
                documentKeyword = keyword,
                inUserIds = inUserIds,
                inCopilotIds = request.copilotIds,
                onlyFollowingUserId = if (request.onlyFollowing) userId else null,
                includeOps = includeOps.ifEmpty { null },
                notIncludeOps = excludeOps.map { it.substring(1) }.ifEmpty { null },
                orderBy = request.orderBy ?: "id",
                desc = request.desc,
                page = page,
                limit = limit,
            ),
        )

        val hasNext = if (keyword.isNullOrEmpty() &&
            request.levelKeyword.isNullOrBlank() &&
            request.uploaderId != null &&
            request.uploaderId != ME &&
            request.operator.isNullOrBlank() &&
            request.copilotIds.isNullOrEmpty()
        ) {
            count > (page * limit)
        } else {
            // 沿用满页即有下一页的约定，即使末页刚好填满。
            copilots.size >= limit
        }

        val names = userService.userNames(copilots.map { it.uploaderId })
        val copilotIds = copilots.map { it.copilotId }
        val commentsCount = caches.commentCounts.getAll(copilotIds) { missing ->
            val counts = commentsAreaRepository.countByCopilotIds(missing)
            missing.associateWith { counts[it] ?: 0L }
        }

        // 个人评分只在详情页查询，列表不逐条加载。
        val infos = copilots.map { copilot ->
            val contentObj = json.parseToJsonElement(copilot.content).jsonObject
            val slimContent = buildJsonObject {
                contentObj.forEach { (key, value) ->
                    if (key != "actions") put(key, value)
                }
            }
            copilot.content = json.encodeToString(slimContent)

            copilot.format(
                null,
                names[copilot.uploaderId] ?: UNKNOWN_USER_NAME,
                commentsCount.getValue(copilot.copilotId),
            )
        }

        val data = CopilotPageInfo(hasNext, page, count, infos)

        homeCache?.let { (key, ttl) ->
            redisCache.addSet("home:$orderBy:copilotIds", copilotIds, ttl)
            redisCache.setCache(key, data, ttl)
        }
        return data
    }

    fun update(loginUserId: Long, request: CopilotCUDRequest) {
        val dto = request.parseContent()
        val copilot = requireEditableCopilot(loginUserId, request.id)
        if (copilot.type != request.copilotType()) throw MaaResultException(MaaStatusCode.COPILOT_TYPE_CHANGE)

        val id = copilot.copilotId
        val visibilityChange = request.status?.takeIf { it != copilot.status }
        copilotRepository.updateContent(id, dto.stageName, request.content, dto.doc?.title, dto.doc?.details, visibilityChange)
        caches.copilots.invalidate(id)
        copilotRepository.replaceOperators(id, dto.opers?.map { it.name }.orEmpty())
        if (visibilityChange == CopilotSetStatus.PRIVATE) deleteCacheWhenMatchCopilotId(id)
    }

    fun rates(userIdOrIpAddress: String, request: CopilotRatingReq) {
        if (!copilotRepository.existsNotDeleted(request.id)) throw MaaResultException(MaaStatusCode.COPILOT_NOT_FOUND)
        val changed = ratingService.rateCopilot(
            request.id,
            userIdOrIpAddress,
            RatingType.fromRatingType(request.rating),
        )
        if (!changed) return
        caches.copilots.invalidate(request.id)

        // 排行按近期评分变动次数，而非好评数。
        redisCache.incZSet(
            "rate:hot:copilotIds",
            request.id.toString(),
            1.0,
            100,
            (3600 * 3).toLong(),
        )
    }

    private fun CopilotEntity.format(rating: RatingEntity?, userName: String, commentsCount: Long) = CopilotInfo(
        id = copilotId,
        type = type,
        videoUrl = if (type == CopilotType.VIDEO) extractVideoUrl(content) else null,
        uploadTime = uploadTime,
        uploaderId = uploaderId.toString(),
        uploader = userName,
        views = views,
        hotScore = hotScore,
        available = true,
        ratingLevel = ratingLevel,
        notEnoughRating = likeCount + dislikeCount <= this@CopilotService.properties.copilot.minValueShowNotEnoughRating,
        ratingRatio = ratingRatio,
        ratingType = (rating?.rating ?: RatingType.NONE).display,
        commentsCount = commentsCount,
        commentStatus = commentStatus,
        content = content,
        like = likeCount,
        dislike = dislikeCount,
        status = status,
    )

    fun notificationStatus(userId: Long, copilotId: Long, status: Boolean) {
        requireEditableCopilot(userId, copilotId)
        copilotRepository.updateNotification(copilotId, status)
    }

    fun commentStatus(userId: Long, copilotId: Long, status: CommentStatus) {
        requireEditableCopilot(userId, copilotId)
        copilotRepository.updateCommentStatus(copilotId, status)
        caches.copilots.invalidate(copilotId)
    }

    private fun requireEditableCopilot(userId: Long, copilotId: Long?): CopilotEntity {
        val cId = copilotId ?: throw MaaResultException(MaaStatusCode.COPILOT_ID_REQUIRED)
        val copilot = copilotRepository.findNotDeletedCopilotId(cId)
            ?: throw MaaResultException(MaaStatusCode.COPILOT_NOT_FOUND, "copilot 不存在")
        if (copilot.uploaderId != userId) throw MaaResultException(MaaStatusCode.COPILOT_EDIT_DENIED)
        return copilot
    }

    /** 删除或转为私有后，清除仍包含该作业的首页缓存。 */
    private fun deleteCacheWhenMatchCopilotId(copilotId: Long) {
        for (orderBy in HOME_PAGE_CACHE_CONFIG.keys) {
            if (redisCache.valueMemberInSet("home:$orderBy:copilotIds", copilotId)) {
                redisCache.removeCacheByPattern("home:$orderBy:*")
            }
        }
    }

    companion object {
        /** 各首页榜单的缓存时长（秒）。 */
        private val HOME_PAGE_CACHE_CONFIG = mapOf(
            "hot" to 3600 * 24L,
            "views" to 3600L,
            "id" to 300L,
        )

        @JvmStatic
        fun getHotScore(copilot: CopilotEntity, lastWeekLike: Long, lastWeekDislike: Long): Double {
            val now = LocalDateTime.now()
            val uploadTime = copilot.uploadTime
            var base = 6.0
            val pastedWeeks = ChronoUnit.WEEKS.between(uploadTime, now) + 1
            base /= ln((pastedWeeks + 1).toDouble())
            val ups = max(lastWeekLike.toDouble(), 1.0).toLong()
            val downs = max(lastWeekDislike.toDouble(), 0.0).toLong()
            val greatRate = ups.toDouble() / (ups + downs)
            if ((ups + downs) >= 5 && downs >= ups) {
                base *= greatRate
            }
            val s = (greatRate * (copilot.views / 10.0) * max((ups + downs) / 10.0, 1.0)) / pastedWeeks
            val order = ln(max(s, 1.0))
            return order + s / 1000.0 + base
        }
    }
}
