package plus.maa.backend.ktor

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.charset
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.ContentConvertException
import io.ktor.serialization.kotlinx.KotlinxSerializationConverter
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.application.receiveType
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.CompressionConfig
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.ApplicationReceivePipeline
import io.ktor.server.request.contentLength
import io.ktor.server.request.contentType
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.get
import io.ktor.server.routing.getAllRoutes
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ExperimentalKtorApi
import jakarta.validation.Validator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.serialization.httpJson
import plus.maa.backend.common.utils.IpUtil
import plus.maa.backend.config.validation.validatorFactory
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.MaaSystemInfo
import plus.maa.backend.handler.legacyFailure
import plus.maa.backend.service.CommentsAreaService
import plus.maa.backend.service.CopilotService
import plus.maa.backend.service.CopilotSetService
import plus.maa.backend.service.EmailService
import plus.maa.backend.service.SiteMessageService
import plus.maa.backend.service.UserService
import plus.maa.backend.service.follow.UserFollowService
import plus.maa.backend.service.jwt.JwtExpiredException
import plus.maa.backend.service.jwt.JwtIdentity
import plus.maa.backend.service.jwt.JwtInvalidException
import plus.maa.backend.service.jwt.JwtService
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.ArkLevelV2Service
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
)

private val servicesKey = AttributeKey<Services>("services")
private val validatorKey = AttributeKey<Validator>("validator")
internal val ApplicationCall.services get() = application.attributes[servicesKey]
internal val ApplicationCall.viewerId get() = principal<JwtIdentity>()?.subject?.toLongOrNull()
internal val ApplicationCall.userId get() = viewerId ?: throw RequestError("401 UNAUTHORIZED", 401)

internal val ApplicationCall.viewerOrIp
    get() = principal<JwtIdentity>()?.subject ?: IpUtil.getIpAddr(request.local.remoteAddress, request::header)

internal val contributorOnly = createRouteScopedPlugin("ContributorOnly") {
    on(AuthenticationChecked) { call ->
        val identity = call.principal<JwtIdentity>() ?: return@on
        if ("1" !in identity.authorities) throw Forbidden()
    }
}

internal fun <T : Any> ApplicationCall.validate(value: T): T {
    val violation = application.attributes[validatorKey].validate(value).firstOrNull()
    if (violation != null) throw QueryError(violation.message)
    return value
}

internal suspend inline fun <reified T> ApplicationCall.success(message: String? = null, crossinline action: suspend Services.() -> T) {
    val result = withContext(services.blockingIo) { services.action() }
    respond(MaaResult.success<T>(message, result))
}

internal class Forbidden : Exception()

private suspend fun ApplicationCall.unauthorized() {
    respond<MaaResult<Unit>>(
        HttpStatusCode.Unauthorized,
        MaaStatusCode.AUTHENTICATION_REQUIRED.legacyFailure("Full authentication is required to access this resource"),
    )
}

fun Application.installApi(jwtHeader: String, services: Services, compression: Boolean = true): RoutingRoot {
    val factory = validatorFactory()
    monitor.subscribe(ApplicationStopped) { factory.close() }
    attributes.put(servicesKey, services)
    attributes.put(validatorKey, factory.validator)
    val json = KotlinxSerializationConverter(httpJson)
    install(ContentNegotiation) { register(ContentType.Application.Json, json) }
    // Ktor 的 ContentType.match 只支持整段通配，不能直接注册 application/*+json。
    receivePipeline.intercept(ApplicationReceivePipeline.Before) {
        val type = context.request.contentType()
        if (type.contentType == "application" && type.contentSubtype.endsWith("+json", ignoreCase = true)) {
            val channel = subject as? ByteReadChannel ?: return@intercept
            val value = json.deserialize(type.charset() ?: Charsets.UTF_8, context.receiveType, channel)
            proceedWith(value ?: throw RequestError("请求体格式错误"))
        }
    }
    install(AutoHeadResponse)
    // Ktor 的 CORS 插件固定放行 HEAD，旧白名单不包含它。
    intercept(ApplicationCallPipeline.Validators) {
        val request = context.request
        val method = if (request.local.method == HttpMethod.Options) {
            request.header(HttpHeaders.AccessControlRequestMethod)
        } else {
            request.local.method.value
        }
        if (method == "HEAD" && request.header(HttpHeaders.Origin) != null) {
            context.respond(HttpStatusCode.Forbidden)
            finish()
        }
    }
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
        exception<Exception> { call, error ->
            if (error.cause is CancellationException) throw error.cause!!
            val result: MaaResult<Unit> = when (error) {
                is CancellationException -> throw error

                is MaaResultException -> error.status.legacyFailure(error.message)

                is Forbidden -> return@exception call.respond<MaaResult<Unit>>(
                    HttpStatusCode.Forbidden,
                    MaaStatusCode.ACCESS_DENIED.legacyFailure(),
                )

                is RequestError -> MaaResult.fail(error.code, error.message)

                is ContentTransformationException -> {
                    val type = call.request.contentType()
                    when {
                        type.contentType == "multipart" && (call.request.contentLength() ?: 0) > 500 * 1024 ->
                            MaaResult.fail(413, "Maximum upload size exceeded")

                        type.contentType == "multipart" && type.parameter("boundary") == null ->
                            MaaResult.fail(413, "Failed to parse multipart servlet request")

                        else -> MaaResult.fail(500, "服务器内部错误")
                    }
                }

                is BadRequestException, is ContentConvertException -> MaaResult.fail(400, "请求体格式错误")

                else -> {
                    call.application.log.error("${call.request.path()}: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
                    MaaResult.fail(500, "服务器内部错误")
                }
            }
            call.respond(result)
        }
    }
    // ConditionalHeaders 在压缩后执行，须先按 Spring 的规则对未压缩正文计算弱 ETag。
    sendPipeline.intercept(ApplicationSendPipeline.ContentEncoding) {
        val query = context.request.local.method == HttpMethod.Get && context.request.path() in listOf("/copilot/query", "/arknights/level")
        context.response.header("X-Content-Type-Options", "nosniff")
        context.response.header("X-Frame-Options", "DENY")
        context.response.header("X-XSS-Protection", "0")
        context.response.header(HttpHeaders.Vary, "Access-Control-Request-Method, Access-Control-Request-Headers")
        if (!context.response.headers.contains(HttpHeaders.CacheControl)) {
            if (query) {
                context.response.header(HttpHeaders.CacheControl, "private, no-cache, max-age=0, must-revalidate")
            } else {
                context.response.header(HttpHeaders.CacheControl, "no-cache, no-store, max-age=0, must-revalidate")
                context.response.header(HttpHeaders.Pragma, "no-cache")
                context.response.header(HttpHeaders.Expires, "0")
            }
        }
        if (!query) return@intercept
        val content = subject as? OutgoingContent.ByteArrayContent ?: return@intercept
        val digest = MessageDigest.getInstance("MD5").digest(content.bytes()).toHexString()
        context.response.header(HttpHeaders.ETag, "W/\"0$digest\"")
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
                        context.call.services.jwt.verifyIdentity(header.substring(7))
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
                        call.unauthorized()
                        challenge.complete()
                    }
                }
            }
        }
    }
    return routing {
        apiRoutes()
        route("/user") { userRoutes() }.describe { tag("CopilotUser") }
    }.apply { installFallbacks() }
}

private fun RoutingRoot.installFallbacks() {
    // 旧安全过滤器按路径鉴权，方法不匹配也要先经过同一组权限检查。
    for ((path, routes) in getAllRoutes().groupBy { checkNotNull(it.parent) }) {
        val methods = routes.map { (it.selector as HttpMethodRouteSelector).method.value }
        val allow = (methods + if ("GET" in methods) listOf("HEAD", "OPTIONS") else listOf("OPTIONS")).joinToString(",")
        path.handle {
            val method = call.request.httpMethod
            if (method != HttpMethod.Options) throw RequestError("请求方法不正确:Request method '$method' is not supported", 405)
            call.response.header(HttpHeaders.Allow, allow)
            call.respond(HttpStatusCode.OK)
        }
    }
    authenticate("Jwt", optional = true) {
        route("{...}") {
            handle {
                val path = call.request.path().trim('/')
                val public = path in listOf("error", "swagger-ui.html", "user/activateAccount") ||
                    listOf("webhook", "copilot/get", "scalar", "v3/api-docs", "swagger-ui").any { path == it || path.startsWith("$it/") }
                if (!public && call.viewerId == null) return@handle call.unauthorized()
                call.respond<MaaResult<Unit>>(HttpStatusCode.NotFound, MaaResult.fail(404, "请求资源 $path 不存在"))
            }
        }
    }
}

@OptIn(ExperimentalKtorApi::class)
private fun Route.apiRoutes() {
    systemRoutes()
    route("/arknights/level") { levelRoutes() }.describe { tag("ArkLevelController") }
    route("/webhook") { webhookRoutes() }.describe { tag("Webhook") }
    get("/version") {
        call.respond(MaaResult.success(call.services.system))
    }.doc<MaaSystemInfo>("getSystemVersion", "获取服务版本", "构建版本和 Git 提交信息", 200, "获取服务版本")
        .describe { tag("System") }
    route("/comments") { commentRoutes() }.describe { tag("CommentArea") }
    route("/follow") { followRoutes() }.describe { tag("UserFollow") }
    route("/message") { messageRoutes() }.describe { tag("SiteMessage") }
    route("/set") { setRoutes() }.describe { tag("CopilotSet") }
    route("/copilot") { copilotRoutes() }.describe { tag("CopilotController") }
}
