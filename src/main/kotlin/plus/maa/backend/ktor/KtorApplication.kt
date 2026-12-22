package plus.maa.backend.ktor

import com.zaxxer.hikari.HikariDataSource
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopPreparing
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.log
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.flywaydb.core.Flyway
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.config.JdbiConfig
import plus.maa.backend.controller.response.MaaSystemInfo
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.ktorm.ArkLevelRepository
import plus.maa.backend.repository.ktorm.CommentsAreaRepository
import plus.maa.backend.repository.ktorm.CopilotRepository
import plus.maa.backend.repository.ktorm.CopilotSetRepository
import plus.maa.backend.repository.ktorm.RatingRepository
import plus.maa.backend.repository.ktorm.RecommendationSnapshotRepository
import plus.maa.backend.repository.ktorm.SiteMessageRepository
import plus.maa.backend.repository.ktorm.UserRepository
import plus.maa.backend.service.CommentsAreaService
import plus.maa.backend.service.CopilotService
import plus.maa.backend.service.CopilotSetService
import plus.maa.backend.service.EmailService
import plus.maa.backend.service.RatingService
import plus.maa.backend.service.SiteMessageService
import plus.maa.backend.service.UserService
import plus.maa.backend.service.follow.UserFollowService
import plus.maa.backend.service.jwt.JwtService
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.ArkLevelV2Service
import plus.maa.backend.service.recommendation.OperatorRecommendationService
import plus.maa.backend.service.sensitiveword.SensitiveWordService
import plus.maa.backend.task.ArkLevelSyncTask
import plus.maa.backend.task.CopilotBackupTask
import plus.maa.backend.task.CopilotScoreRefreshTask
import plus.maa.backend.task.CopilotSetScoreRefreshTask
import plus.maa.backend.task.startBackgroundTasks
import java.util.Properties
import java.util.concurrent.Executor
import java.util.concurrent.Executors

fun main(args: Array<String>) {
    val config = BackendConfig.load(args)
    System.setProperty("zoot.log.file", config.logFile)
    System.setProperty("zoot.log.history", config.logMaxHistory.toString())
    System.setProperty("zoot.log.clean", config.logCleanHistoryOnStart.toString())
    embeddedServer(CIO, host = config.host, port = config.port) { configureBackend(config) }.start(wait = true)
}

fun Application.configureBackend(config: BackendConfig) {
    val properties = config.properties
    val jwt = JwtService(properties)
    val info = properties.info
    val version = buildInfo("META-INF/build-info.properties", "build.").getProperty("version")
    val system = MaaSystemInfo(info.title, info.description, checkNotNull(version), buildInfo("git.properties", "git."))

    val resources = ArrayDeque<AutoCloseable>()
    fun <T : AutoCloseable> T.managed(): T = also { resources.addFirst(it) }
    monitor.subscribe(ApplicationStopped) {
        for (resource in resources) {
            try {
                resource.close()
            } catch (e: Exception) {
                log.error("关闭资源失败: ${resource.javaClass.name}: ${e.javaClass.name}")
            }
        }
    }
    val blockingIo = Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher().managed()
    val pool = HikariDataSource(config.hikari).managed()
    if (config.flywayEnabled) {
        Flyway.configure().dataSource(pool)
            .baselineOnMigrate(config.baselineOnMigrate)
            .baselineVersion(config.baselineVersion)
            .load().migrate()
    }
    val db = JdbiConfig(pool).jdbi()
    val cache = RedisCache(Math.toIntExact(properties.cache.defaultExpire), config.valkey.valkey().managed())
    val github = GithubRepository(httpJson).managed()
    val jobs = SupervisorJob()
    val background = CoroutineScope(jobs + CoroutineExceptionHandler { _, e -> log.error("后台任务失败: ${e.javaClass.name}") })
    AutoCloseable {
        runBlocking {
            withTimeoutOrNull(5000) { jobs.cancelAndJoin() } ?: log.warn("等待后台任务停止超时")
        }
    }.managed()
    val levelRepo = ArkLevelRepository(db)
    val v2 = ArkLevelV2Service(levelRepo)
    val levels = ArkLevelService(properties, github, cache, levelRepo, ArkLevelEntityConverter(), blockingIo, v2::onArkLevelsChanged)
    val users = UserRepository(db)
    val executor = Executor { action -> background.launch(blockingIo) { action.run() } }
    // 沿用原邮件线程池的并发上限，慢 SMTP 不阻塞浏览量落库。
    val notifications = blockingIo.limitedParallelism(Runtime.getRuntime().availableProcessors() * 2)
    val email = EmailService(properties, config.noSend, cache) { action -> background.launch(notifications) { action.run() } }
    val userService = UserService(users, email, jwt)
    val copilotRepo = CopilotRepository(db)
    val ratingRepo = RatingRepository(db)
    val ratings = RatingService(ratingRepo)
    val recommendations = OperatorRecommendationService(
        copilotRepo,
        ratingRepo,
        levelRepo,
        levels,
        RecommendationSnapshotRepository(db),
        background,
        blockingIo,
    )
    val commentRepo = CommentsAreaRepository(db)
    val words = SensitiveWordService(properties, httpJson)
    val messages = SiteMessageService(SiteMessageRepository(db), users)
    val comments = CommentsAreaService(commentRepo, ratings, copilotRepo, userService, email, words)
    val service = CopilotService(
        copilotRepo, ratings, httpJson, levels, cache, userService, users, commentRepo, properties, words, messages, executor,
    )
    val setRepo = CopilotSetRepository(db)
    val sets = CopilotSetService(setRepo, cache, userService, executor)
    val levelTask = ArkLevelSyncTask(levels, background)
    val backup = CopilotBackupTask(properties, copilotRepo, levels, github, background, blockingIo)
    val routes = installApi(
        properties.jwt.header,
        Services(
            system, jwt, service, userService, email, sets, comments, UserFollowService(users), messages,
            levels, v2, recommendations, levelTask, backup,
            properties.webhook.levelSyncApiKey, blockingIo,
        ),
        config.compression,
    )
    routes.apiDocs(properties, system.version)
    val timers = background.startBackgroundTasks(
        properties.taskCron,
        blockingIo,
        levelTask,
        backup,
        CopilotScoreRefreshTask(copilotRepo, ratingRepo, levels, cache),
        CopilotSetScoreRefreshTask(setRepo, copilotRepo),
        recommendations,
    )
    monitor.subscribe(ApplicationStopPreparing) { timers.cancel() }
}

internal fun buildInfo(path: String, prefix: String): Properties {
    val values = Properties()
    checkNotNull(BackendConfig::class.java.classLoader.getResourceAsStream(path)) { "缺少 $path" }.use { values.load(it) }
    return Properties().apply {
        for (key in values.stringPropertyNames()) setProperty(key.removePrefix(prefix), values.getProperty(key))
    }
}
