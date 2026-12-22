package plus.maa.backend.ktor

import com.zaxxer.hikari.HikariDataSource
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.log
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.asCoroutineDispatcher
import org.flywaydb.core.Flyway
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.info.GitProperties
import org.springframework.core.env.Environment
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.SimpleCommandLinePropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import plus.maa.backend.common.utils.converter.ArkLevelEntityConverter
import plus.maa.backend.config.JdbiConfig
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.config.ValkeyConfig
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.controller.SystemController.MaaSystemInfo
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
import plus.maa.backend.service.UserDetailServiceImpl
import plus.maa.backend.service.UserService
import plus.maa.backend.service.follow.UserFollowService
import plus.maa.backend.service.jwt.JwtService
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.ArkLevelV2Service
import plus.maa.backend.service.level.ArkLevelsSyncedEvent
import plus.maa.backend.service.recommendation.OperatorRecommendationService
import plus.maa.backend.service.sensitiveword.SensitiveWordService
import plus.maa.backend.task.ArkLevelSyncTask
import plus.maa.backend.task.CopilotBackupTask
import java.util.Properties
import java.util.concurrent.Executors

fun main(args: Array<String>) {
    val env = StandardEnvironment()
    env.propertySources.addFirst(SimpleCommandLinePropertySource(*args))
    // 试运行只读外置配置，避免 profile 拼错时 Flyway 回退到仓库内的远程数据库。
    env.propertySources.addLast(
        MapPropertySource("ktor", mapOf("spring.config.location" to "optional:file:./,optional:file:./config/")),
    )
    ConfigDataEnvironmentPostProcessor.applyTo(env)
    require(!env.getProperty("spring.datasource.url").isNullOrBlank()) {
        "请用外置配置或 --spring.datasource.url 指定隔离数据库"
    }
    embeddedServer(
        CIO,
        host = env.getProperty("server.address", "127.0.0.1"),
        port = env.getProperty("server.port", "8848").toInt(),
    ) { configureBackend(env) }.start(wait = true)
}

fun Application.configureBackend(env: Environment) {
    val binder = Binder.get(env)
    val properties = MaaCopilotProperties()
    binder.bind("maa-copilot", Bindable.ofInstance(properties))
    val jwt = JwtService(properties)
    val info = properties.info
    val version = buildInfo("META-INF/build-info.properties", "build.").getProperty("version")
    val system = MaaSystemInfo(info.title, info.description, checkNotNull(version), GitProperties(buildInfo("git.properties", "git.")))
    val valkeyConfig = ValkeyConfig()
    binder.bind("spring.data.redis", Bindable.ofInstance(valkeyConfig))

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
    val pool = HikariDataSource().managed().apply {
        jdbcUrl = env.getRequiredProperty("spring.datasource.url")
        username = env.getRequiredProperty("spring.datasource.username")
        password = env.getRequiredProperty("spring.datasource.password")
        binder.bind("spring.datasource.hikari", Bindable.ofInstance(this))
    }
    Flyway.configure().dataSource(pool)
        .baselineOnMigrate(env.getProperty("spring.flyway.baseline-on-migrate", "false").toBooleanStrict())
        .baselineVersion(env.getProperty("spring.flyway.baseline-version", "1"))
        .load().migrate()
    val db = JdbiConfig(pool).jdbi()
    val cache = RedisCache(Math.toIntExact(properties.cache.defaultExpire), valkeyConfig.valkey().managed())
    val json = SerializationConfig().kotlinJson()
    val github = GithubRepository(json).managed()
    val levelRepo = ArkLevelRepository(db)
    val v2 = ArkLevelV2Service(levelRepo)
    val levels = ArkLevelService(properties, github, cache, levelRepo, ArkLevelEntityConverter()) {
        v2.onArkLevelsChanged(ArkLevelsSyncedEvent)
    }
    val users = UserRepository(db)
    val email = EmailService(properties, env.getProperty("debug.email.no-send", "false").toBoolean(), cache, blockingIo.executor)
    val userService = UserService(users, email, BCryptPasswordEncoder(), UserDetailServiceImpl(users), jwt)
    val copilotRepo = CopilotRepository(db)
    val ratingRepo = RatingRepository(db)
    val ratings = RatingService(ratingRepo)
    val recommendations = OperatorRecommendationService(copilotRepo, ratingRepo, levelRepo, levels, RecommendationSnapshotRepository(db))
    val commentRepo = CommentsAreaRepository(db)
    val words = SensitiveWordService(DefaultResourceLoader(), properties, json)
    val messages = SiteMessageService(SiteMessageRepository(db), users)
    val comments = CommentsAreaService(commentRepo, ratings, copilotRepo, userService, email, words)
    val service = CopilotService(copilotRepo, ratings, json, levels, cache, userService, users, commentRepo, properties, words, messages)
    val sets = CopilotSetService(CopilotSetRepository(db), cache, userService)
    installApi(
        properties.jwt.header,
        Services(
            system, jwt, service, userService, email, sets, comments, UserFollowService(users), messages,
            levels, v2, recommendations, ArkLevelSyncTask(levels), CopilotBackupTask(properties, copilotRepo, levels, github),
            properties.webhook.levelSyncApiKey, blockingIo,
        ),
    )
}

internal fun buildInfo(path: String, prefix: String): Properties {
    val values = Properties()
    ClassPathResource(path).inputStream.use { values.load(it) }
    return Properties().apply {
        for (key in values.stringPropertyNames()) setProperty(key.removePrefix(prefix), values.getProperty(key))
    }
}
