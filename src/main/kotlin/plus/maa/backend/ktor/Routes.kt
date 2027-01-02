package plus.maa.backend.ktor

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLDecodeException
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.ContentConvertException
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.MissingRequestParameterException
import io.ktor.server.plugins.ParameterConversionException
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.CompressionConfig
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ExperimentalKtorApi
import jakarta.validation.Validator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import plus.maa.backend.cache.LocalCaches
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.common.utils.IpUtil
import plus.maa.backend.config.validation.validatorFactory
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.MaaSystemInfo
import plus.maa.backend.service.CommentsAreaService
import plus.maa.backend.service.CopilotService
import plus.maa.backend.service.CopilotSetService
import plus.maa.backend.service.EmailService
import plus.maa.backend.service.SiteMessageService
import plus.maa.backend.service.UserModerationService
import plus.maa.backend.service.UserService
import plus.maa.backend.service.follow.UserFollowService
import plus.maa.backend.service.jwt.JwtExpiredException
import plus.maa.backend.service.jwt.JwtIdentity
import plus.maa.backend.service.jwt.JwtInvalidException
import plus.maa.backend.service.jwt.JwtService
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.ArkLevelV2Service
import plus.maa.backend.service.model.UserRole
import plus.maa.backend.service.recommendation.OperatorRecommendationService
import plus.maa.backend.task.ArkLevelSyncTask
import plus.maa.backend.task.CopilotBackupTask
import java.security.MessageDigest

class Services(
    val system: MaaSystemInfo,
    val jwt: JwtService,
    val copilots: CopilotService,
    val users: UserService,
    val email: EmailService,
    val sets: CopilotSetService,
    val comments: CommentsAreaService,
    val follows: UserFollowService,
    val messages: SiteMessageService,
    val levels: ArkLevelService,
    val v2: ArkLevelV2Service,
    val recommendations: OperatorRecommendationService,
    val levelTask: ArkLevelSyncTask,
    val backup: CopilotBackupTask,
    val apiKey: String,
    val blockingIo: CoroutineDispatcher,
    val caches: LocalCaches,
    val moderation: UserModerationService,
)

private val servicesKey = AttributeKey<Services>("services")
private val validatorKey = AttributeKey<Validator>("validator")
internal val ApplicationCall.services get() = application.attributes[servicesKey]
internal val ApplicationCall.viewerId get() = principal<JwtIdentity>()?.subject?.toLongOrNull()
internal val ApplicationCall.userId get() = viewerId ?: throw RequestError("请先登录", 401)

internal val ApplicationCall.viewerOrIp
    get() = principal<JwtIdentity>()?.subject ?: IpUtil.getIpAddr(request.local.remoteAddress, request::header)

internal val contributorOnly = createRouteScopedPlugin("ContributorOnly") {
    on(AuthenticationChecked) { call ->
        val identity = call.principal<JwtIdentity>() ?: return@on
        if (identity.authorities.none { it == UserRole.USER.name || it == UserRole.ADMIN.name }) throw Forbidden()
    }
}

internal fun <T : Any> ApplicationCall.validate(value: T): T {
    val violation = application.attributes[validatorKey].validate(value).firstOrNull()
    if (violation != null) throw RequestError("参数校验错误: ${violation.message}")
    return value
}

internal suspend fun <T> RoutingContext.blocking(action: Services.() -> T): T {
    val services = call.services
    return withContext(services.blockingIo) { services.action() }
}

internal suspend inline fun <reified T> ApplicationCall.success(data: T, message: String? = null) =
    respond(MaaResult.success<T>(message, data))

internal class ResponseCache(val control: String, val version: String?)
private val responseCacheKey = AttributeKey<ResponseCache>("responseCache")

internal suspend inline fun <reified T> ApplicationCall.cachedSuccess(data: T, control: String, version: String? = null) {
    attributes.put(responseCacheKey, ResponseCache(control, version))
    try {
        success(data)
    } finally {
        // 序列化失败后，StatusPages 会在同一个 call 上重新发送错误响应。
        attributes.remove(responseCacheKey)
    }
}

internal class Forbidden : Exception()

private suspend fun ApplicationCall.failure(status: HttpStatusCode, message: String) =
    respond<MaaResult<Unit>>(status, MaaResult.fail(status.value, message))

fun Application.installApi(jwtHeader: String, services: Services, compression: Boolean = true): RoutingRoot {
    val factory = validatorFactory()
    monitor.subscribe(ApplicationStopped) { factory.close() }
    attributes.put(servicesKey, services)
    attributes.put(validatorKey, factory.validator)
    install(ContentNegotiation) { json(httpJson) }
    install(AutoHeadResponse)
    install(CORS) {
        anyHost()
        allowCredentials = true
        allowMethod(HttpMethod.Put)
        allowMethod(HttpMethod.Delete)
        allowHeaders { !it.equals(HttpHeaders.ContentType, ignoreCase = true) }
        allowNonSimpleContentTypes = true
        maxAgeInSeconds = 3600
    }
    install(StatusPages) {
        status(HttpStatusCode.NotFound) { call, status -> call.failure(status, "请求资源不存在") }
        status(HttpStatusCode.MethodNotAllowed) { call, status -> call.failure(status, "请求方法不正确") }
        exception<Exception> { call, error ->
            if (error.cause is CancellationException) throw error.cause!!
            val result: MaaResult<Unit> = when (error) {
                is CancellationException -> throw error

                is MaaResultException -> MaaResult.fail(error.status.code, error.message)

                is Forbidden -> return@exception call.failure(HttpStatusCode.Forbidden, "权限不足")

                is RequestError -> MaaResult.fail(error.code, error.message)

                is MissingRequestParameterException -> MaaResult.fail(400, "请求参数缺失:${error.parameterName}")

                is ParameterConversionException -> MaaResult.fail(400, "参数校验错误: ${error.parameterName}")

                is URLDecodeException -> MaaResult.fail(400, "查询参数编码错误")

                is ContentTransformationException, is BadRequestException, is ContentConvertException -> MaaResult.fail(400, "请求体格式错误")

                else -> {
                    call.application.log.error("${call.request.path()}: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
                    MaaResult.fail(500, "服务器内部错误")
                }
            }
            call.respond(result)
        }
    }
    // gzip 与未压缩响应共用弱 ETag，须在压缩前计算。
    sendPipeline.intercept(ApplicationSendPipeline.ContentEncoding) {
        context.response.header("X-Content-Type-Options", "nosniff")
        context.response.header("X-Frame-Options", "DENY")
        context.response.header("X-XSS-Protection", "0")
        context.response.header(HttpHeaders.Vary, "Access-Control-Request-Method, Access-Control-Request-Headers")
        val cache = context.attributes.getOrNull(responseCacheKey)
        val content = subject as? OutgoingContent.ByteArrayContent
        if (cache == null || content == null) {
            context.response.header(HttpHeaders.CacheControl, "no-store")
            return@intercept
        }
        context.response.header(HttpHeaders.CacheControl, cache.control)
        if (cache.version != null) {
            context.response.header(HttpHeaders.ETag, "W/\"${cache.version}\"")
            return@intercept
        }
        if (context.request.local.method != HttpMethod.Get ||
            context.request.path() !in listOf("/copilot/query", "/arknights/level")
        ) {
            return@intercept
        }
        val digest = MessageDigest.getInstance("MD5").digest(content.bytes()).toHexString()
        context.response.header(HttpHeaders.ETag, "W/\"$digest\"")
    }
    install(ConditionalHeaders)
    if (compression) {
        install(Compression) {
            mode = CompressionConfig.Mode.CompressResponse
            gzip { minimumSize(2048) }
        }
    }
    return registerRoutes(jwtHeader)
}

@OptIn(ExperimentalKtorApi::class)
internal fun Application.registerRoutes(jwtHeader: String): RoutingRoot {
    install(Authentication) {
        provider("Jwt") {
            authenticate { context ->
                val header = context.call.request.header(jwtHeader)
                val identity = if (header != null && header.startsWith("Bearer ")) {
                    try {
                        val signed = context.call.services.jwt.verifyIdentity(header.substring(7))
                        val services = context.call.services
                        withContext(services.blockingIo) { services.users.currentIdentity(signed) } ?: throw Forbidden()
                    } catch (_: JwtInvalidException) {
                        null
                    } catch (_: JwtExpiredException) {
                        null
                    }
                } else {
                    null
                }
                if (identity != null) {
                    context.principal(identity)
                } else {
                    // 公开路由将失效令牌视为匿名，受保护路由才执行 challenge。
                    context.challenge("jwt", AuthenticationFailedCause.NoCredentials) { challenge, call ->
                        call.failure(HttpStatusCode.Unauthorized, "请先登录")
                        challenge.complete()
                    }
                }
            }
        }
    }
    return routing {
        systemRoutes()
        route("/arknights/level") { levelRoutes() }.describe { tag("ArkLevelController") }
        route("/webhook") { webhookRoutes() }.describe { tag("Webhook") }
        get("/version") {
            call.success(call.services.system)
        }.doc<MaaSystemInfo>("getSystemVersion", "获取服务版本", "构建版本和 Git 提交信息", description = "获取服务版本")
            .describe { tag("System") }
        route("/comments") { commentRoutes() }.describe { tag("CommentArea") }
        route("/follow") { followRoutes() }.describe { tag("UserFollow") }
        route("/message") { messageRoutes() }.describe { tag("SiteMessage") }
        route("/set") { setRoutes() }.describe { tag("CopilotSet") }
        route("/copilot") { copilotRoutes() }.describe { tag("CopilotController") }
        route("/admin") { adminRoutes() }.describe { tag("Admin") }
        route("/user") { userRoutes() }.describe { tag("CopilotUser") }
    }
}
