package plus.maa.backend.ktor

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.post
import io.ktor.utils.io.ExperimentalKtorApi
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.external.Webhook
import plus.maa.backend.controller.SystemController.CacheStatInfo
import plus.maa.backend.controller.SystemController.CacheStatInfo.Companion.covert
import plus.maa.backend.controller.response.MaaResult
import kotlin.reflect.typeOf
import plus.maa.backend.cache.InternalComposeCache as Cache

@OptIn(ExperimentalKtorApi::class)
internal fun Route.systemRoutes() {
    get("/") {
        delay(1000)
        // 旧异步根接口保留驼峰字段和显式 null。
        val result = MaaResult.success<Unit>("Maa Copilot Server is Running", null)
        call.respondText(Json.encodeToString(result), ContentType.Application.Json)
    }.doc<Unit>("test", "检查服务是否就绪", "服务运行提示，响应会延迟一秒", 200, "检查服务是否就绪", result = typeOf<MaaResult<*>>())
        .describe { tag("System") }
    get("/cache/stat") {
        val stats = mapOf(
            "copilot" to Cache.getCopilotCacheStat().covert(),
            "user" to Cache.getMaaUserCacheStat().covert(),
            "commentCount" to Cache.getCommentCountStat().covert(),
        )
        call.respond(MaaResult.success(stats))
    }.doc<Map<String, CacheStatInfo>>(
        "getIntraProcessCacheStat",
        "返回进程内缓存统计信息",
        "按缓存名称分组的命中、加载和淘汰统计",
        200,
        "返回进程内缓存统计信息",
    ).describe { tag("System") }
}

@OptIn(ExperimentalKtorApi::class)
internal fun Route.webhookRoutes() {
    fun hook(path: String, id: String, status: HttpStatusCode = HttpStatusCode.OK, submit: Services.() -> Unit) {
        post(path) {
            val key = call.services.apiKey
            if (key == Webhook.MISSING) throw RequestError("404 NOT_FOUND", 404)
            if (key != call.request.header("X-API-Key")) throw RequestError("401 UNAUTHORIZED \"Invalid API key\"", 401)
            call.services.submit()
            call.respond(status)
        }.doc<Unit>(id, null, status.description, status.value, result = null)
            .describe { security { requirement("API_Key") } }
    }
    hook("copilots/sync", "syncCopilots", HttpStatusCode.Accepted) {
        if (!backup.backupCopilots()) throw MaaResultException(MaaStatusCode.BACKUP_UNAVAILABLE)
    }
    hook("levels/sync", "levelsUpdate") { levelTask.syncArkLevels() }
    hook("levels/open-status/sync", "levelOpenStatusUpdate") { levelTask.updateOpenStatus() }
}
