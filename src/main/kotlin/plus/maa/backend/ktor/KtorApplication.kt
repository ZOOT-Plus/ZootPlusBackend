package plus.maa.backend.ktor

import com.zaxxer.hikari.HikariDataSource
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopPreparing
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.ServerReady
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
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.config.JdbiConfig
import plus.maa.backend.controller.response.MaaSystemInfo
import plus.maa.backend.repository.ArkLevelRepository
import plus.maa.backend.repository.CommentsAreaRepository
import plus.maa.backend.repository.CopilotRepository
import plus.maa.backend.repository.CopilotSetRepository
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.repository.RatingRepository
import plus.maa.backend.repository.RecommendationSnapshotRepository
import plus.maa.backend.repository.RedisCache
import plus.maa.backend.repository.SiteMessageRepository
import plus.maa.backend.repository.UserModerationRepository
import plus.maa.backend.repository.UserRepository
import plus.maa.backend.service.CommentsAreaService
import plus.maa.backend.service.CopilotService
import plus.maa.backend.service.CopilotSetService
import plus.maa.backend.service.EmailService
import plus.maa.backend.service.RatingService
import plus.maa.backend.service.SiteMessageService
import plus.maa.backend.service.UserModerationService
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
import plus.maa.backend.task.prepareBackgroundTasks
import java.util.Properties
import java.util.concurrent.Executor
import java.util.concurrent.Executors

fun main(args: Array<String>) {
    System.setProperty("zoot.log.file", System.getenv("LOGGING_FILE_NAME") ?: "./logs/latest.log")
    val cli = commandLineConfig(args)
    embeddedServer(CIO, cli.environment, configure = { takeFrom(cli.engineConfig) }) {
        configureBackend()
    }.start(wait = true)
}

fun Application.configureBackend() {
    val config = BackendConfig(environment.config)
    val properties = config.properties
    val jwt = JwtService(properties)
    val info = properties.info
    val system = MaaSystemInfo(info.title, info.description, buildVersion(), buildInfo("git.properties"))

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
    val valkey = config.valkey.valkey().managed()
    val pool = HikariDataSource(config.hikari).managed()
    if (config.flywayEnabled) {
        Flyway.configure().dataSource(pool)
            .baselineOnMigrate(config.baselineOnMigrate)
            .baselineVersion(config.baselineVersion)
            .load().migrate()
    }
    val db = JdbiConfig(pool).jdbi()
    val cache = RedisCache(Math.toIntExact(properties.cache.defaultExpire), valkey)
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
    val localCaches = LocalCaches()
    val userService = UserService(users, email, jwt, localCaches)
    val copilotRepo = CopilotRepository(db)
    val ratingRepo = RatingRepository(db)
    val ratings = RatingService(ratingRepo)
    val recommendations = OperatorRecommendationService(
        copilotRepo,
        levelRepo,
        levels,
        RecommendationSnapshotRepository(db),
        background,
        blockingIo,
    )
    val commentRepo = CommentsAreaRepository(db)
    val words = SensitiveWordService(properties, httpJson)
    val messages = SiteMessageService(SiteMessageRepository(db), users)
    val comments = CommentsAreaService(commentRepo, ratings, copilotRepo, userService, email, words, localCaches)
    val service = CopilotService(
        copilotRepo, ratings, httpJson, levels, cache, userService, localCaches, commentRepo, properties, words, messages, executor,
    )
    val setRepo = CopilotSetRepository(db)
    val sets = CopilotSetService(setRepo, cache, userService, executor)
    val levelTask = ArkLevelSyncTask(levels, background)
    val backup = CopilotBackupTask(properties.backup, copilotRepo, levelRepo, github, background, blockingIo)
    val routes = installApi(
        properties.jwt.header,
        Services(
            system, jwt, service, userService, email, sets, comments, UserFollowService(users), messages,
            levels, v2, recommendations, levelTask, backup,
            properties.webhook.levelSyncApiKey, blockingIo, localCaches,
            UserModerationService(UserModerationRepository(db), localCaches, cache),
        ),
        config.compression,
    )
    if (config.apiDocsEnabled) routes.apiDocs(properties, system.version)
    val timers = background.prepareBackgroundTasks(
        properties.taskCron,
        blockingIo,
        levelTask,
        backup,
        CopilotScoreRefreshTask(copilotRepo, ratingRepo, levels, cache),
        CopilotSetScoreRefreshTask(setRepo, copilotRepo),
        recommendations,
    )
    monitor.subscribe(ServerReady) { timers.start() }
    monitor.subscribe(ApplicationStopPreparing) { timers.cancel() }
}

internal fun buildVersion(): String = checkNotNull(buildInfo("META-INF/build-info.properties").getProperty("build.version"))

private fun buildInfo(path: String) = Properties().apply {
    checkNotNull(BackendConfig::class.java.classLoader.getResourceAsStream(path)) { "缺少 $path" }.use { load(it) }
}
