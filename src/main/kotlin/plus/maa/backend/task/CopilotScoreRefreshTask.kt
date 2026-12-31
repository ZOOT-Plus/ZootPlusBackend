package plus.maa.backend.task

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import plus.maa.backend.repository.CopilotRatingCounts
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.CopilotScoreRow
import plus.maa.backend.repository.RatingRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.service.level.ArkLevelService
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.ln
import kotlin.math.max

class CopilotScoreRefreshTask(
    private val copilotRepo: CopilotRepository,
    private val ratingRepo: RatingRepository,
    private val arkLevelService: ArkLevelService,
    private val redisCache: RedisCache,
) {
    suspend fun refreshHotScores() {
        currentCoroutineContext().ensureActive()
        val now = LocalDateTime.now()
        val counts = ratingRepo.copilotRatingCountsSince(now.minusDays(7))
        val pageSize = 1000
        var fromId = Long.MIN_VALUE
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = copilotRepo.findScorePage(fromId, pageSize)
            if (page.isEmpty()) break
            refresh(page, counts, now)
            val lastId = page.last().copilotId
            if (page.size < pageSize || lastId == Long.MAX_VALUE) break
            fromId = lastId + 1
        }

        redisCache.removeCacheByPattern("home:hot:*")
    }

    /** 按近期评分变动次数选取前 100 份作业，不按总评分排序。 */
    suspend fun refreshTop100HotScores() {
        val keys = redisCache.getZSetReverse("rate:hot:copilotIds", 0, 99)
        val copilots = copilotRepo.findScoreInputs(keys.map(String::toLong))
        if (copilots.isEmpty()) return

        val now = LocalDateTime.now()
        refresh(copilots, ratingRepo.copilotRatingCountsSince(now.minusDays(7), keys), now)

        redisCache.removeCache("rate:hot:copilotIds")
        redisCache.removeCacheByPattern("home:hot:*")
    }

    private suspend fun refresh(copilots: List<CopilotScoreRow>, counts: Map<String, CopilotRatingCounts>, now: LocalDateTime) {
        val context = currentCoroutineContext()
        val changed = mutableMapOf<Long, Double>()
        for (copilot in copilots) {
            context.ensureActive()
            var hotScore = score(copilot, counts[copilot.copilotId.toString()], now)
            val level = arkLevelService.findByLevelIdFuzzy(copilot.stageName)
            // 关闭后才上传的作业不降权。
            if (level?.closeTime != null &&
                false == level.isOpen &&
                copilot.firstUploadTime.isBefore(level.closeTime)
            ) {
                hotScore /= 100.0
            }
            if (hotScore != copilot.hotScore) changed[copilot.copilotId] = hotScore
        }
        context.ensureActive()
        if (changed.isNotEmpty()) copilotRepo.batchUpdateHotScores(changed)
    }

    private fun score(copilot: CopilotScoreRow, votes: CopilotRatingCounts?, now: LocalDateTime): Double {
        val weeks = ChronoUnit.WEEKS.between(copilot.uploadTime, now) + 1
        var base = 6.0 / ln((weeks + 1).toDouble())
        val likes = max(votes?.likes ?: 0L, 1L)
        val dislikes = votes?.dislikes ?: 0L
        val total = likes + dislikes
        val ratio = likes.toDouble() / total
        if (total >= 5 && dislikes >= likes) base *= ratio
        val score = ratio * (copilot.views / 10.0) * max(total / 10.0, 1.0) / weeks
        return ln(max(score, 1.0)) + score / 1000.0 + base
    }
}
