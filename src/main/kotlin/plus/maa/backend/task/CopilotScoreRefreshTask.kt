package plus.maa.backend.task

import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.Rating
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.repository.ktorm.RatingRepository
import plus.maa.backend.service.CopilotService.Companion.getHotScore
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.model.RatingCount
import plus.maa.backend.service.model.RatingType
import java.time.LocalDateTime

@Component
class CopilotScoreRefreshTask(
    private val copilotRepo: CopilotRepository,
    private val ratingRepo: RatingRepository,
    private val arkLevelService: ArkLevelService,
    private val redisCache: RedisCache,
) {
    @Scheduled(cron = "0 30 4 * * ?", zone = "Asia/Shanghai")
    fun refreshHotScores() {
        var offset = 0
        val pageSize = 1000
        val count = copilotRepo.countNotDeleted()
        var copilots = copilotRepo.findNotDeletedPage(offset, pageSize)

        while (copilots.isNotEmpty()) {
            val copilotIds = copilots.map { copilot ->
                copilot.copilotId
            }.toList()
            refresh(copilotIds, copilots)
            offset += pageSize
            if (offset.toLong() >= count) {
                break
            }
            copilots = copilotRepo.findNotDeletedPage(offset, pageSize)
        }

        redisCache.removeCacheByPattern("home:hot:*")
    }

    /** 按近期评分变动次数选取前 100 份作业，不按总评分排序。 */
    @Scheduled(cron = "0 0 8-20/3 * * ?", zone = "Asia/Shanghai")
    fun refreshTop100HotScores() {
        val copilotIds = redisCache.getZSetReverse("rate:hot:copilotIds", 0, 99)?.map {
            it.toLong()
        }
        if (copilotIds.isNullOrEmpty()) {
            return
        }

        val copilots = copilotRepo.findByIdsAndNotDeleted(copilotIds)
        if (copilots.isEmpty()) {
            return
        }

        refresh(copilotIds, copilots)

        redisCache.removeCache("rate:hot:copilotIds")
        redisCache.removeCacheByPattern("home:hot:*")
    }

    private fun refresh(copilotIds: Collection<Long>, copilots: Iterable<CopilotEntity>) {
        val now = LocalDateTime.now()
        val ids = copilotIds.map { it.toString() }
        val likeCounts = counts(ids, RatingType.LIKE, now.minusDays(7))
        val dislikeCounts = counts(ids, RatingType.DISLIKE, now.minusDays(7))
        val likeCountMap = likeCounts.associate { it.key to it.count }
        val dislikeCountMap = dislikeCounts.associate { it.key to it.count }
        for (copilot in copilots) {
            val likeCount = likeCountMap.getOrDefault(copilot.copilotId.toString(), 1L)
            val dislikeCount = dislikeCountMap.getOrDefault(copilot.copilotId.toString(), 0L)
            var hotScore = getHotScore(copilot, likeCount, dislikeCount)
            val level = arkLevelService.findByLevelIdFuzzy(copilot.stageName)
            // 关闭后才上传的作业不降权。
            if (level?.closeTime != null &&
                false == level.isOpen &&
                copilot.firstUploadTime.isBefore(level.closeTime)
            ) {
                hotScore /= 100.0
            }
            copilot.hotScore = hotScore
        }
        copilotRepo.batchUpdateHotScores(copilots.associate { it.copilotId to it.hotScore })
    }

    private fun counts(keys: Collection<String?>, rating: RatingType, startTime: LocalDateTime): List<RatingCount> {
        return ratingRepo.countByTypeKeyInRatingAfter(
            Rating.KeyType.COPILOT,
            keys.filterNotNull(),
            rating,
            startTime,
        )
    }
}
