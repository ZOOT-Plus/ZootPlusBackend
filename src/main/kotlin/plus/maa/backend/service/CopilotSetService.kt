package plus.maa.backend.service

import io.github.oshai.kotlinlogging.KotlinLogging
import plus.maa.backend.common.Constants.COPILOT_SET_VIEW_KEY
import plus.maa.backend.common.Constants.ME
import plus.maa.backend.common.Constants.VISITED_FLAG
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.PageRequest
import plus.maa.backend.common.controller.PagedDTO
import plus.maa.backend.common.utils.converter.toDetailRes
import plus.maa.backend.common.utils.converter.toListRes
import plus.maa.backend.controller.request.copilotset.CopilotSetCreateReq
import plus.maa.backend.controller.request.copilotset.CopilotSetModCopilotsReq
import plus.maa.backend.controller.request.copilotset.CopilotSetQuery
import plus.maa.backend.controller.request.copilotset.CopilotSetUpdateReq
import plus.maa.backend.controller.response.copilotset.CopilotSetListRes
import plus.maa.backend.controller.response.copilotset.CopilotSetRes
import plus.maa.backend.repository.CopilotSetRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.entity.CopilotSetEntity
import plus.maa.backend.repository.entity.setCopilotIdsWithCheck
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

        copilotSetRepository.insertEntity(entity, verifyUploader = true)
        return entity.id
    }

    private fun updateOwnedSet(id: Long, userId: Long, action: String = "修改", change: (CopilotSetEntity) -> Unit) {
        copilotSetRepository.updateLocked(id) { set ->
            if (set.banId != null) throw MaaResultException(MaaStatusCode.COPILOT_SET_NOT_FOUND)
            if (set.creatorId != userId) {
                throw MaaResultException(MaaStatusCode.COPILOT_SET_DENIED, "您不是该作业集的创建者，无权${action}该作业集")
            }
            change(set)
        }
    }

    fun addCopilotIds(req: CopilotSetModCopilotsReq, userId: Long) {
        updateOwnedSet(req.id, userId) { it.setCopilotIdsWithCheck(it.copilotIds + req.copilotIds) }
    }

    fun removeCopilotIds(req: CopilotSetModCopilotsReq, userId: Long) {
        updateOwnedSet(req.id, userId) { it.setCopilotIdsWithCheck(it.copilotIds - req.copilotIds.toSet()) }
    }

    fun update(req: CopilotSetUpdateReq, userId: Long) {
        updateOwnedSet(req.id, userId) { set ->
            if (!req.name.isNullOrBlank()) set.name = req.name
            if (req.description != null) set.description = req.description
            if (req.status != null) set.status = req.status
            if (req.copilotIds != null) set.setCopilotIdsWithCheck(req.copilotIds)
            set.updateTime = LocalDateTime.now()
        }
    }

    /** 作者删除保留原有按 ID 查看详情行为；平台封禁的作业集禁止访问。 */
    fun delete(id: Long, userId: Long) {
        log.info { "delete copilot set for id: $id, userId: $userId" }
        updateOwnedSet(id, userId, "删除") { it.delete = true }
    }

    fun query(req: CopilotSetQuery, userId: Long?): PagedDTO<CopilotSetListRes> {
        if (req.page <= 0) throw MaaResultException(MaaStatusCode.INVALID_PAGE_SIZE, "页码必须大于零")
        if (req.limit <= 0) throw MaaResultException(MaaStatusCode.INVALID_PAGE_SIZE)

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

        val page = copilotSetRepository.querySets(
            userId = userId,
            onlyFollowing = req.onlyFollowing && userId != null,
            creatorId = targetCreatorId,
            keyword = keyword,
            copilotIds = requiredIds,
            request = PageRequest(req.page - 1, req.limit),
        )

        val names = userService.userNames(page.items.map { it.creatorId })
        val results = page.items.map { it.toListRes(names[it.creatorId] ?: UNKNOWN_USER_NAME) }

        return PagedDTO(page.hasNext, page.totalPages, page.total, results)
    }

    private fun requireSet(id: Long): CopilotSetEntity {
        val set = copilotSetRepository.findById(id) ?: throw MaaResultException(MaaStatusCode.COPILOT_SET_NOT_FOUND)
        if (set.banId != null || userService.isBanned(set.creatorId)) {
            throw MaaResultException(MaaStatusCode.COPILOT_SET_NOT_FOUND)
        }
        return set
    }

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
        return copilotSet.toDetailRes(userService.userName(copilotSet.creatorId))
    }
}
