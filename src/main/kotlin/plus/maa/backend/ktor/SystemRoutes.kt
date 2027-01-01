package plus.maa.backend.ktor

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.openapi.describe
import io.ktor.server.routing.post
import io.ktor.utils.io.ExperimentalKtorApi
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.external.Webhook
import plus.maa.backend.controller.response.CacheStatInfo
import plus.maa.backend.controller.response.CacheStatInfo.Companion.covert
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.task.CopilotBackupTask
import kotlin.reflect.typeOf

@OptIn(ExperimentalKtorApi::class)
internal fun Route.systemRoutes() {
    get("/") {
        call.respond(MaaResult.success<Unit>("Maa Copilot Server is Running", null))
    }.doc<Unit>("test", "检查服务是否就绪", "服务运行提示", description = "检查服务是否就绪", result = typeOf<MaaResult<*>>())
        .describe { tag("System") }
    get("/cache/stat") {
        val caches = call.services.caches
        val stats = mapOf(
            "copilot" to caches.copilots.stats().covert(),
            "user" to caches.userNames.stats().covert(),
            "commentCount" to caches.commentCounts.stats().covert(),
        )
        call.success(stats)
    }.doc<Map<String, CacheStatInfo>>(
        "getIntraProcessCacheStat",
        "返回进程内缓存统计信息",
        "按缓存名称分组的命中、加载和淘汰统计",
        description = "返回进程内缓存统计信息",
    ).describe { tag("System") }
}

private fun ApplicationCall.checkWebhookKey() {
    val key = services.apiKey
    if (key == Webhook.MISSING || key.isBlank()) throw RequestError("Webhook 未启用", 404)
    if (key != request.header("X-API-Key")) throw RequestError("无效的 API Key", 401)
}

@OptIn(ExperimentalKtorApi::class)
internal fun Route.webhookRoutes() {
    fun hook(path: String, id: String, status: HttpStatusCode = HttpStatusCode.OK, submit: Services.() -> Unit) {
        post(path) {
            call.checkWebhookKey()
            call.services.submit()
            call.respond(status)
        }.doc<Unit>(id, null, status.description, status.value, result = null)
            .describe { security { requirement("API_Key") } }
    }
    hook("copilots/sync", "syncCopilots", HttpStatusCode.Accepted) {
        if (!backup.backupCopilots()) throw MaaResultException(MaaStatusCode.BACKUP_UNAVAILABLE)
    }
    post("copilots/backup/full") {
        call.checkWebhookKey()
        val status = when (call.services.backup.startFullBackup()) {
            CopilotBackupTask.Start.ACCEPTED -> HttpStatusCode.Accepted
            CopilotBackupTask.Start.BUSY -> HttpStatusCode.Conflict
            CopilotBackupTask.Start.DISABLED -> HttpStatusCode.ServiceUnavailable
        }
        call.respond(status)
    }.doc<Unit>("backupAllCopilots", "触发全量作业备份", "已受理", 202, result = null)
        .describe {
            security { requirement("API_Key") }
            responses {
                response(409) { description = "备份正在执行" }
                response(503) { description = "备份不可用" }
            }
        }
    get("copilots/backup/status") {
        call.checkWebhookKey()
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.success(call.services.backup.status)
    }.doc<CopilotBackupTask.BackupStatus>("getCopilotBackupStatus", "本实例最近一次作业备份状态")
        .describe { security { requirement("API_Key") } }
    hook("levels/sync", "levelsUpdate") { levelTask.syncArkLevels() }
    hook("levels/open-status/sync", "levelOpenStatusUpdate") { levelTask.updateOpenStatus() }
}
