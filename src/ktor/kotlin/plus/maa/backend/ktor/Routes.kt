package plus.maa.backend.ktor

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.AuthenticationFailedCause
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.CompressionConfig
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.conditionalheaders.ConditionalHeaders
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ExperimentalKtorApi
import jakarta.validation.Validation
import jakarta.validation.Validator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.controller.SystemController.MaaSystemInfo
import plus.maa.backend.controller.request.copilot.CopilotCUDRequest
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.copilot.CopilotPageInfo
import plus.maa.backend.handler.legacyFailure
import plus.maa.backend.service.CopilotService
import plus.maa.backend.service.EmailService
import plus.maa.backend.service.UserService
import plus.maa.backend.service.jwt.JwtExpiredException
import plus.maa.backend.service.jwt.JwtIdentity
import plus.maa.backend.service.jwt.JwtInvalidException
import plus.maa.backend.service.jwt.JwtService
import java.security.MessageDigest
import kotlin.reflect.typeOf

class Services(
    val system: MaaSystemInfo,
    val jwt: JwtService,
    val copilots: CopilotService,
    val users: UserService,
    val email: EmailService,
    val blockingIo: CoroutineDispatcher,
)

private val servicesKey = AttributeKey<Services>("services")
private val validatorKey = AttributeKey<Validator>("validator")
internal val ApplicationCall.services get() = application.attributes[servicesKey]
internal val ApplicationCall.viewerId get() = principal<JwtIdentity>()?.subject?.toLongOrNull()
internal val ApplicationCall.userId get() = viewerId ?: throw RequestError("401 UNAUTHORIZED", 401)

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

fun Application.installApi(jwtHeader: String, services: Services) {
    val factory = Validation.buildDefaultValidatorFactory()
    monitor.subscribe(ApplicationStopped) { factory.close() }
    attributes.put(servicesKey, services)
    attributes.put(validatorKey, factory.validator)
    install(ContentNegotiation) { json(SerializationConfig().kotlinJson()) }
    // Ktor 的 CORS 插件固定放行 HEAD，旧白名单不包含它。
    intercept(ApplicationCallPipeline.Validators) {
        val request = context.request
        val method = if (request.httpMethod == HttpMethod.Options) {
            request.header(HttpHeaders.AccessControlRequestMethod)
        } else {
            request.httpMethod.value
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
            val result: MaaResult<Unit> = when (error) {
                is CancellationException -> throw error

                is MaaResultException -> error.status.legacyFailure(error.message)

                is Forbidden -> return@exception call.respond<MaaResult<Unit>>(
                    HttpStatusCode.Forbidden,
                    MaaStatusCode.ACCESS_DENIED.legacyFailure(),
                )

                is RequestError -> MaaResult.fail(error.code, error.message)

                is BadRequestException, is ContentTransformationException -> {
                    if (error.cause is CancellationException) throw error.cause!!
                    MaaResult.fail(400, "请求体格式错误")
                }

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
        val query = context.request.path() == "/copilot/query"
        if (!context.response.headers.contains(HttpHeaders.CacheControl)) {
            val policy = if (query) "private, no-cache, max-age=0, must-revalidate" else "no-cache, no-store, max-age=0, must-revalidate"
            context.response.header(HttpHeaders.CacheControl, policy)
        }
        if (!query) return@intercept
        val content = subject as? OutgoingContent.ByteArrayContent ?: return@intercept
        val digest = MessageDigest.getInstance("MD5").digest(content.bytes()).toHexString()
        context.response.header(HttpHeaders.ETag, "W/\"0$digest\"")
    }
    install(ConditionalHeaders)
    install(Compression) {
        mode = CompressionConfig.Mode.CompressResponse
        gzip { minimumSize(2048) }
    }
    registerRoutes(jwtHeader)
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
                        call.respond<MaaResult<Unit>>(
                            HttpStatusCode.Unauthorized,
                            MaaStatusCode.AUTHENTICATION_REQUIRED.legacyFailure("Full authentication is required to access this resource"),
                        )
                        challenge.complete()
                    }
                }
            }
        }
    }
    return routing {
        apiRoutes()
        route("/user") { userRoutes() }.describe { tag("CopilotUser") }
    }
}

@OptIn(ExperimentalKtorApi::class)
private fun Route.apiRoutes() {
    get("/version") {
        call.respond(MaaResult.success(call.services.system))
    }.doc<MaaSystemInfo>("getSystemVersion", "获取服务版本", "构建版本和 Git 提交信息", 200, "获取服务版本")
        .describe { tag("System") }
    route("/copilot") { copilotRoutes() }.describe { tag("CopilotController") }
}

private fun Route.copilotRoutes() {
    authenticate("Jwt", optional = true) {
        get("query") {
            val userId = call.principal<JwtIdentity>()?.subject?.toLongOrNull()
            val query = call.request.copilotQuery()
            call.response.header(HttpHeaders.CacheControl, "private, max-age=3, must-revalidate")
            val page = withContext(call.services.blockingIo) { call.services.copilots.queriesCopilot(userId, query) }
            call.respond(MaaResult.success(page))
        }.doc<CopilotPageInfo>("queriesCopilot", "分页查询作业，提供登录凭据时查询用户自己的作业", "作业信息") {
            copilotQueryParameters()
        }
    }
    authenticate("Jwt") {
        post("upload") {
            val user = checkNotNull(call.principal<JwtIdentity>())
            if ("1" !in user.authorities) {
                return@post call.respond<MaaResult<Unit>>(HttpStatusCode.Forbidden, MaaStatusCode.ACCESS_DENIED.legacyFailure())
            }
            val request = call.validate(call.receive<CopilotCUDRequest>())
            call.success { copilots.upload(user.subject.toLong(), request) }
        }.doc<Long>("uploadCopilot", "上传作业", "上传作业结果", body = typeOf<CopilotCUDRequest>())
    }
}
