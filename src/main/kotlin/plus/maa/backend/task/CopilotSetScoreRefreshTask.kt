package plus.maa.backend.task

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.CopilotSetRepository
import plus.maa.backend.repository.CopilotSetScoreRow
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

class CopilotSetScoreRefreshTask(
    private val copilotSetRepository: CopilotSetRepository,
    private val copilotRepository: CopilotRepository,
) {
    private val log = KotlinLogging.logger {}

    suspend fun refresh() {
        val pageSize = 1000
        var fromId = Long.MIN_VALUE
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = copilotSetRepository.findScorePage(fromId, pageSize)
            if (page.isEmpty()) return
            val lastId = page.last().id
            try {
                refreshPage(page)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error(e) { "刷新作业集 ${page.first().id}..$lastId 热度失败" }
            }
            if (page.size < pageSize || lastId == Long.MAX_VALUE) return
            fromId = lastId + 1
        }
    }

    private suspend fun refreshPage(page: List<CopilotSetScoreRow>) {
        val context = currentCoroutineContext()
        val ids = page.flatMapTo(HashSet<Long>()) {
            context.ensureActive()
            it.copilotIds
        }
        context.ensureActive()
        val hotScores = if (ids.isEmpty()) emptyMap() else copilotRepository.findHotScores(ids)
        val changed = mutableMapOf<Long, Double>()
        for (set in page) {
            context.ensureActive()
            // 原 SQL IN 对同一作业只计一次，缺失或已删除的作业不计入分母。
            val scores = set.copilotIds.toSet().mapNotNull(hotScores::get)
            val score = score(set, scores)
            if (score != set.hotScore) changed[set.id] = score
        }
        context.ensureActive()
        if (changed.isNotEmpty()) copilotSetRepository.batchUpdateHotScores(changed)
    }

    private fun score(copilotSet: CopilotSetScoreRow, scores: List<Double>): Double {
        val now = LocalDateTime.now()
        val createTime = copilotSet.createTime

        var base = 5.0

        val pastedWeeks = ChronoUnit.WEEKS.between(createTime, now) + 1
        base /= ln((pastedWeeks + 1).toDouble())

        val avgCopilotScore = if (scores.isEmpty()) 0.0 else scores.average()

        // 作业数量加成（但有上限，避免无意义堆积）
        val copilotCountBonus = min(scores.size.toDouble() / 10.0, 2.0)

        val viewsFactor = copilotSet.views / 100.0

        val score = (avgCopilotScore * copilotCountBonus * max(viewsFactor, 1.0)) / pastedWeeks
        val order = ln(max(score, 1.0))

        return order + score / 1000.0 + base
    }
}
