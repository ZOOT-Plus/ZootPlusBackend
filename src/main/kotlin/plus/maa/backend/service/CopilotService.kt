package plus.maa.backend.service

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.springframework.stereotype.Service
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
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.entity.Copilot
import plus.maa.backend.repository.entity.Copilot.OperationGroup
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.repository.entity.UserEntity
import plus.maa.backend.repository.ktorm.CommentsAreaRepository
import plus.maa.backend.repository.ktorm.CopilotQueryRequest
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.repository.ktorm.UserRepository
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.model.CommentStatus
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType
import plus.maa.backend.service.model.RatingType
import plus.maa.backend.service.sensitiveword.SensitiveWordService
import java.math.RoundingMode
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ln
import kotlin.math.max
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import plus.maa.backend.cache.InternalComposeCache as Cache

@Service
class CopilotService(
    private val copilotRepository: CopilotRepository,
    private val ratingService: RatingService,
    private val json: Json,
    private val levelService: ArkLevelService,
    private val redisCache: RedisCache,
    private val userRepository: UserService,
    private val userRepo: UserRepository,
    private val commentsAreaRepository: CommentsAreaRepository,
    private val properties: MaaCopilotProperties,
    private val sensitiveWordService: SensitiveWordService,
    private val siteMessageService: SiteMessageService,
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
            status = request.status,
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
        if (request.status == CopilotSetStatus.PUBLIC) {
            try {
                siteMessageService.notifyCopilotPublished(loginUserId, copilotId, entity.title)
            } catch (e: Exception) {
                log.error(e) { "创建作业发布站内信失败, copilotId: $copilotId" }
            }
        }
        return copilotId
    }

    fun delete(loginUserId: Long, copilotIdToDelete: Long?) = userEditCopilot(loginUserId, copilotIdToDelete) {
        delete = true
        deleteTime = LocalDateTime.now()
    }.apply {
        deleteCacheWhenMatchCopilotId(copilotId)
        Cache.invalidateCopilotInfoByCid(copilotId)
    }

    fun getCopilotById(userIdOrIpAddress: String, id: Long): CopilotInfo? {
        val result = Cache.getCopilotCache(id) {
            copilotRepository.findNotDeletedCopilotId(id)?.run {
                CopilotInnerCacheInfo(this.copy())
            }
        }?.let {
            val copilot = it.info
            val maaUser = userRepository.findByUserIdOrDefaultInCache(copilot.uploaderId)

            val commentsCount = Cache.getCommentCountCache(copilot.copilotId) { cid ->
                commentsAreaRepository.countByCopilotId(cid, false)
            }
            val personalRating = ratingService.findPersonalRatingOfCopilot(userIdOrIpAddress, id)
            copilot.format(
                personalRating,
                maaUser.userName,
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
                Thread.startVirtualThread {
                    copilotRepository.incrViews(id)
                }
            }
        }?.run {
            first.copy(views = second.get())
        }
    }

    fun queriesCopilot(userId: Long?, request: CopilotQueriesRequest): CopilotPageInfo {
        val cacheTimeout = AtomicLong()
        val cacheKey = AtomicReference<String?>()
        val setKey = AtomicReference<String>()
        val keyword = request.document?.trim()
        if (request.page <= 3 &&
            keyword.isNullOrEmpty() &&
            request.levelKeyword.isNullOrBlank() &&
            request.uploaderId.isNullOrBlank() &&
            request.operator.isNullOrBlank() &&
            request.copilotIds.isNullOrEmpty() &&
            request.type == null &&
            !request.onlyFollowing
        ) {
            request.orderBy?.blankAsNull()
                ?.let { key -> HOME_PAGE_CACHE_CONFIG[key] }
                ?.let { t ->
                    cacheTimeout.set(t)
                    setKey.set(String.format("home:%s:copilotIds", request.orderBy))
                    cacheKey.set(String.format("home:%s:%s", request.orderBy, request.hashCode()))
                    redisCache.getCache<CopilotPageInfo>(cacheKey.get()!!)
                }?.let { return it }
        }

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

        var inCopilotIds: List<Long>? = request.copilotIds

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

        val ops = request.operator?.removeQuotes()?.split(",")?.filterNot(String::isBlank)
        var includeOps: List<String>? = null
        var notIncludeOps: List<String>? = null
        if (ops != null) {
            val g = ops.groupBy { it.startsWith('~') }
            if (!g[true].isNullOrEmpty()) {
                notIncludeOps = g[true]?.map { it.substring(1) }
            }
            if (!g[false].isNullOrEmpty()) {
                includeOps = g[false]
            }
        }

        val (copilots, count) = copilotRepository.queryCopilots(
            CopilotQueryRequest(
                type = request.type,
                status = requestStatus,
                stageNameKeyword = stageNameKeyword,
                stageNames = stageNames,
                documentKeyword = keyword,
                inUserIds = inUserIds,
                inCopilotIds = inCopilotIds,
                onlyFollowingUserId = if (request.onlyFollowing) userId else null,
                includeOps = includeOps,
                notIncludeOps = notIncludeOps,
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

        val userIds = copilots.map { it.uploaderId }

        val maaUsers = hashMapOf<Long, UserEntity>()
        val remainingUserIds = userIds.filter { userId ->
            val info = Cache.getMaaUserCache(userId.toString())?.also {
                maaUsers[userId] = it
            }
            info == null
        }.toList()
        if (remainingUserIds.isNotEmpty()) {
            val users = userRepo.findAllById(remainingUserIds)
            users.forEach {
                maaUsers[it.userId] = it
                Cache.setUserCache(it.userId.toString(), it)
            }
        }

        val copilotIds = copilots.map { it.copilotId }
        val commentsCount = hashMapOf<Long, Long>()
        val remainingCopilotIds = copilotIds.filter { copilotId ->
            val c = Cache.getCommentCountCache(copilotId)?.also {
                commentsCount[copilotId] = it
            }
            c == null
        }.toList()

        if (remainingCopilotIds.isNotEmpty()) {
            val existedCount = commentsAreaRepository.findByCopilotId(remainingCopilotIds, false)
                .groupBy { it.copilotId }
                .mapValues { it.value.size.toLong() }
            copilotIds.forEach { copilotId ->
                val count = existedCount[copilotId] ?: 0
                commentsCount[copilotId] = count
                Cache.setCommentCountCache(copilotId, count)
            }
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
                maaUsers.getOrDefault(copilot.uploaderId, UserEntity.UNKNOWN).userName,
                commentsCount[copilot.copilotId] ?: 0,
            )
        }

        val data = CopilotPageInfo(hasNext, page, count, infos)

        if (cacheKey.get() != null) {
            redisCache.addSet(setKey.get(), copilotIds, cacheTimeout.get().seconds)
            redisCache.setCache(cacheKey.get()!!, data, cacheTimeout.get().seconds)
        }
        return data
    }

    fun update(loginUserId: Long, request: CopilotCUDRequest) {
        var cIdToDeleteCache: Long? = null

        val dto = request.parseContent()
        val requestType = request.copilotType()
        userEditCopilot(loginUserId, request.id) {
            if (type != requestType) {
                throw MaaResultException(MaaStatusCode.COPILOT_TYPE_CHANGE)
            }

            if (status == CopilotSetStatus.PUBLIC && request.status == CopilotSetStatus.PRIVATE) cIdToDeleteCache = copilotId

            stageName = dto.stageName
            title = dto.doc?.title ?: title
            details = dto.doc?.details ?: details
            content = request.content
            status = request.status
            uploadTime = LocalDateTime.now()
        }.apply {
            Cache.invalidateCopilotInfoByCid(copilotId)
            copilotRepository.replaceOperators(copilotId, dto.opers?.map { it.name } ?: emptyList())
        }

        cIdToDeleteCache?.let {
            deleteCacheWhenMatchCopilotId(it)
        }
    }

    fun rates(userIdOrIpAddress: String, request: CopilotRatingReq) {
        val copilot = copilotRepository.findNotDeletedCopilotId(request.id)
            ?: throw MaaResultException(MaaStatusCode.COPILOT_NOT_FOUND)

        val ratingChange = ratingService.rateCopilot(
            request.id,
            userIdOrIpAddress,
            RatingType.fromRatingType(request.rating),
        )
        val (likeCountChange, dislikeCountChange) = ratingService.calcLikeChange(ratingChange)

        if (likeCountChange == 0L && dislikeCountChange == 0L) return

        val likeCount = (copilot.likeCount + likeCountChange).coerceAtLeast(0)
        val ratingCount = (likeCount + copilot.dislikeCount + dislikeCountChange).coerceAtLeast(0)

        val rawRatingLevel = if (ratingCount != 0L) likeCount.toDouble() / ratingCount else 0.0
        val ratingLevel = rawRatingLevel.toBigDecimal().setScale(1, RoundingMode.HALF_UP).toDouble()
        copilot.likeCount = likeCount
        copilot.dislikeCount = ratingCount - likeCount
        copilot.ratingLevel = (ratingLevel * 10).toInt()
        copilot.ratingRatio = ratingLevel
        copilotRepository.updateEntity(copilot)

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

    fun notificationStatus(userId: Long, copilotId: Long, status: Boolean) = userEditCopilot(userId, copilotId) {
        notification = status
    }

    fun commentStatus(userId: Long, copilotId: Long, status: CommentStatus) = userEditCopilot(userId, copilotId) {
        commentStatus = status
    }

    fun userEditCopilot(userId: Long?, copilotId: Long?, edit: CopilotEntity.() -> Unit): CopilotEntity {
        val cId = copilotId ?: throw MaaResultException(MaaStatusCode.COPILOT_ID_REQUIRED)
        val copilot = copilotRepository.findNotDeletedCopilotId(cId)
            ?: throw MaaResultException(MaaStatusCode.COPILOT_NOT_FOUND, "copilot 不存在")
        if (copilot.uploaderId != userId) throw MaaResultException(MaaStatusCode.COPILOT_EDIT_DENIED)
        copilot.apply(edit)
        copilotRepository.updateEntity(copilot)
        return copilot
    }

    /** 删除或转为私有后，清除仍包含该作业的首页缓存。 */
    private fun deleteCacheWhenMatchCopilotId(copilotId: Long) {
        for (k in HOME_PAGE_CACHE_CONFIG.keys) {
            val key = String.format("home:%s:copilotIds", k)
            val pattern = String.format("home:%s:*", k)
            if (redisCache.valueMemberInSet(key, copilotId)) {
                redisCache.removeCacheByPattern(pattern)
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
