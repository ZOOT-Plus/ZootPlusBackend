package plus.maa.backend.service

import io.github.oshai.kotlinlogging.KotlinLogging
import plus.maa.backend.common.Constants.COPILOT_SET_VIEW_KEY
import plus.maa.backend.common.Constants.ME
import plus.maa.backend.common.Constants.VISITED_FLAG
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.controller.PagedDTO
import plus.maa.backend.common.utils.converter.toDetailRes
import plus.maa.backend.common.utils.converter.toListRes
import plus.maa.backend.controller.request.copilotset.CopilotSetCreateReq
import plus.maa.backend.controller.request.copilotset.CopilotSetModCopilotsReq
import plus.maa.backend.controller.request.copilotset.CopilotSetQuery
import plus.maa.backend.controller.request.copilotset.CopilotSetUpdateReq
import plus.maa.backend.controller.response.copilotset.CopilotSetListRes
import plus.maa.backend.controller.response.copilotset.CopilotSetRes
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.entity.CopilotSetEntity
import plus.maa.backend.repository.entity.setCopilotIdsWithCheck
import plus.maa.backend.repository.ktorm.CopilotSetRepository
import java.time.LocalDateTime
import java.util.concurrent.Executor
import kotlin.time.Duration.Companion.hours

class CopilotSetService(
    private val copilotSetRepository: CopilotSetRepository,
    private val redisCache: RedisCache,
    private val userService: UserService,
    private val background: Executor,
) {
    private val log = KotlinLogging.logger { }

    fun create(req: CopilotSetCreateReq, userId: Long): Long {
        val now = LocalDateTime.now()

        val entity = CopilotSetEntity(
            name = req.name,
            description = req.description,
            copilotIds = emptyList(),
            views = 0L,
            hotScore = 0.0,
            creatorId = userId,
            createTime = now,
            updateTime = now,
            status = req.status,
            delete = false,
        )
        entity.setCopilotIdsWithCheck(req.copilotIds)

        copilotSetRepository.insertEntity(entity)
        return entity.id
    }

    private fun ownedSet(id: Long, userId: Long, action: String = "修改"): CopilotSetEntity {
        val set = requireSet(id)
        if (set.creatorId != userId) throw MaaResultException(MaaStatusCode.COPILOT_SET_DENIED, "您不是该作业集的创建者，无权${action}该作业集")
        return set
    }

    fun addCopilotIds(req: CopilotSetModCopilotsReq, userId: Long) {
        val copilotSet = ownedSet(req.id, userId)
        copilotSet.setCopilotIdsWithCheck(copilotSet.copilotIds + req.copilotIds)
        copilotSetRepository.updateEntity(copilotSet)
    }

    fun removeCopilotIds(req: CopilotSetModCopilotsReq, userId: Long) {
        val copilotSet = ownedSet(req.id, userId)
        copilotSet.setCopilotIdsWithCheck(copilotSet.copilotIds - req.copilotIds.toSet())
        copilotSetRepository.updateEntity(copilotSet)
    }

    fun update(req: CopilotSetUpdateReq, userId: Long) {
        val copilotSet = ownedSet(req.id, userId)
        if (!req.name.isNullOrBlank()) {
            copilotSet.name = req.name
        }
        if (req.description != null) {
            copilotSet.description = req.description
        }
        if (req.status != null) {
            copilotSet.status = req.status
        }
        if (req.copilotIds != null) {
            copilotSet.setCopilotIdsWithCheck(req.copilotIds)
        }
        copilotSet.updateTime = LocalDateTime.now()
        copilotSetRepository.updateEntity(copilotSet)
    }

    /** 软删除后不再出现在列表中，仍可按 ID 查看详情。 */
    fun delete(id: Long, userId: Long) {
        log.info { "delete copilot set for id: $id, userId: $userId" }
        val copilotSet = ownedSet(id, userId, "删除")
        copilotSet.delete = true
        copilotSetRepository.updateEntity(copilotSet)
    }

    fun query(req: CopilotSetQuery, userId: Long?): PagedDTO<CopilotSetListRes> {
        val page = req.page - 1
        val limit = req.limit
        val offset = page * limit

        val targetCreatorId: Long? = if (!req.creatorId.isNullOrBlank()) {
            if (req.creatorId == ME && userId != null) {
                userId
            } else {
                req.creatorId.toLongOrNull() ?: return PagedDTO(false, 0, 0, emptyList())
            }
        } else {
            null
        }

        val keyword = req.keyword?.takeIf { it.isNotBlank() }?.let { "%$it%" }

        val requiredIds = req.copilotIds?.takeIf { it.isNotEmpty() }?.toSet()

        val (copilotSets, totalCount) = copilotSetRepository.querySets(
            userId = userId,
            onlyFollowing = req.onlyFollowing && userId != null,
            creatorId = targetCreatorId,
            keyword = keyword,
            copilotIds = requiredIds,
            offset = offset,
            limit = limit,
        )

        val hasNext = (offset + limit) < totalCount
        val totalPages = ((totalCount + limit - 1) / limit).toInt()

        val results = copilotSets.map { cs ->
            val user = userService.findByUserIdOrDefaultInCache(cs.creatorId)
            cs.toListRes(user.userName)
        }

        return PagedDTO(hasNext, totalPages, totalCount, results)
    }

    private fun requireSet(id: Long): CopilotSetEntity =
        copilotSetRepository.findById(id) ?: throw MaaResultException(MaaStatusCode.COPILOT_SET_NOT_FOUND)

    fun get(id: Long, userIdOrIpAddress: String): CopilotSetRes {
        val copilotSet = requireSet(id)
        val key = COPILOT_SET_VIEW_KEY(id, userIdOrIpAddress)
        val visitResult = redisCache.setCacheIfAbsent(
            key,
            VISITED_FLAG,
            1.hours,
        )

        if (visitResult) {
            background.execute {
                copilotSetRepository.incrViews(id)
            }
        }
        val userName = userService.findByUserIdOrDefaultInCache(copilotSet.creatorId).userName
        return copilotSet.toDetailRes(userName)
    }
}
