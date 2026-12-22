package plus.maa.backend.task

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import plus.maa.backend.repository.entity.CopilotEntity
import plus.maa.backend.repository.entity.CopilotSetEntity
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.repository.ktorm.CopilotSetRepository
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
        val total = copilotSetRepository.countNotDeleted()
        if (total == 0L) {
            log.info { "没有需要更新的作业集" }
            return
        }

        val pageSize = 1000
        var offset = 0

        while (offset.toLong() < total) {
            currentCoroutineContext().ensureActive()
            try {
                val copilotSets = copilotSetRepository.findNotDeletedPage(offset, pageSize)

                if (copilotSets.isEmpty()) break

                val scoreMap = mutableMapOf<Long, Double>()
                copilotSets.forEach { s ->
                    currentCoroutineContext().ensureActive()
                    try {
                        val copilots = if (s.copilotIds.isEmpty()) {
                            emptyList()
                        } else {
                            copilotRepository.findByIdsAndNotDeleted(s.copilotIds)
                        }

                        scoreMap[s.id] = score(s, copilots)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log.error(e) { "计算作业集 ${s.id} 热度分数失败" }
                    }
                }

                if (scoreMap.isNotEmpty()) {
                    copilotSetRepository.batchUpdateHotScores(scoreMap)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error(e) { "处理第 ${offset / pageSize + 1} 页时出错" }
            } finally {
                offset += pageSize
            }
        }
    }

    private fun score(copilotSet: CopilotSetEntity, copilots: List<CopilotEntity>): Double {
        val now = LocalDateTime.now()
        val createTime = copilotSet.createTime

        var base = 5.0

        val pastedWeeks = ChronoUnit.WEEKS.between(createTime, now) + 1
        base /= ln((pastedWeeks + 1).toDouble())

        val avgCopilotScore = if (copilots.isNotEmpty()) {
            copilots.map { it.hotScore }.average()
        } else {
            0.0
        }

        // 作业数量加成（但有上限，避免无意义堆积）
        val copilotCountBonus = min(copilots.size.toDouble() / 10.0, 2.0)

        val viewsFactor = copilotSet.views / 100.0

        val score = (avgCopilotScore * copilotCountBonus * max(viewsFactor, 1.0)) / pastedWeeks
        val order = ln(max(score, 1.0))

        return order + score / 1000.0 + base
    }
}
