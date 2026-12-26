package plus.maa.backend.task

import com.cronutils.model.CronType
import com.cronutils.model.definition.CronDefinitionBuilder
import com.cronutils.model.time.ExecutionTime
import com.cronutils.parser.CronParser
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import plus.maa.backend.config.external.TaskCron
import plus.maa.backend.service.recommendation.OperatorRecommendationService
import java.time.Duration
import java.time.InstantSource
import java.time.ZoneId
import kotlin.time.toKotlinDuration

private val log = KotlinLogging.logger { }
private val shanghai = ZoneId.of("Asia/Shanghai")

internal class BackgroundTask(
    private val scope: CoroutineScope,
    name: String,
    private val action: suspend () -> Unit,
) {
    private val handler = CoroutineExceptionHandler { _, error -> log.error(error) { "${name}失败" } }
    private var running: Job? = null

    @Synchronized
    fun start(): Boolean {
        if (running?.isCompleted == false) return false
        val job = scope.launch(handler, start = CoroutineStart.LAZY) { action() }
        running = job
        return job.start()
    }
}

/** 启动前校验 cron，等服务就绪再启动 Job。取消 Job 只停止定时触发，不中断已开始的工作。 */
fun CoroutineScope.prepareBackgroundTasks(
    cron: TaskCron,
    blockingIo: CoroutineDispatcher,
    levels: ArkLevelSyncTask,
    backup: CopilotBackupTask,
    scores: CopilotScoreRefreshTask,
    setScores: CopilotSetScoreRefreshTask,
    recommendations: OperatorRecommendationService,
    clock: InstantSource = InstantSource.system(),
): Job {
    val parser = CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.SPRING53))
    val schedules = mutableListOf<Pair<ExecutionTime, () -> Unit>>()

    fun schedule(expression: String, trigger: () -> Unit) {
        if (expression != "-") schedules += ExecutionTime.forCron(parser.parse(expression)) to trigger
    }

    // 作业集热度依赖作业热度，沿用串行刷新。
    val scoreLock = Mutex()
    fun score(expression: String, name: String, refresh: suspend () -> Unit) {
        val task = BackgroundTask(this, name) {
            scoreLock.withLock { withContext(blockingIo) { refresh() } }
        }
        schedule(expression, task::start)
    }

    schedule(cron.arkLevel, levels::syncArkLevels)
    schedule(cron.copilotUpdate, backup::backupCopilots)
    schedule("0 0-15/15 4 * * ?", levels::updateOpenStatus)
    score("0 30 4 * * ?", "刷新作业热度", scores::refreshHotScores)
    score("0 0 8-20/3 * * ?", "刷新近期评分作业热度", scores::refreshTop100HotScores)
    score("0 0 5 * * ?", "刷新作业集热度", setScores::refresh)
    schedule("0 0 0 * * *", recommendations::refresh)

    return launch(start = CoroutineStart.LAZY) {
        levels.repairMissingActivityNamesOnStartup()
        levels.backfillUpdatedAtOnStartup()
        supervisorScope {
            for ((time, trigger) in schedules) {
                launch { runSchedule(time, clock, trigger) }
            }
        }
    }
}

private suspend fun CoroutineScope.runSchedule(time: ExecutionTime, clock: InstantSource, trigger: () -> Unit) {
    while (isActive) {
        val now = clock.instant().atZone(shanghai)
        val next = time.nextExecution(now.withNano(0)).orElse(null) ?: break
        delay(Duration.between(now, next).toKotlinDuration())
        try {
            trigger()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error(e) { "触发定时任务失败：$next" }
        }
    }
}
