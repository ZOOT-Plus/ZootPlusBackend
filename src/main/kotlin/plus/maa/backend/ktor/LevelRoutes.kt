package plus.maa.backend.ktor

import io.ktor.http.HttpHeaders
import io.ktor.openapi.GenericElement
import io.ktor.openapi.JsonSchema
import io.ktor.openapi.JsonType
import io.ktor.server.request.queryString
import io.ktor.server.response.header
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.builtins.serializer
import plus.maa.backend.controller.response.copilot.ArkLevelInfo
import plus.maa.backend.controller.response.copilot.LevelPayload
import plus.maa.backend.controller.response.copilot.LevelVersions
import plus.maa.backend.service.level.LevelCachePolicy

internal fun Route.levelRoutes() {
    get {
        call.success { levels.arkLevelInfos }
    }.doc<List<ArkLevelInfo>>("getLevels", "获取关卡数据", "关卡数据")
    get("v2") {
        val params = call.params
        val lite = params.boolean("lite", false, emptyAsDefault = true)
        val withSize = params.boolean("withSize", false, emptyAsDefault = true)
        val version = call.request.queryParameters["v"]
        call.success {
            val snapshot = v2.snapshot(lite)
            val policy = LevelCachePolicy.cacheControl(version, snapshot.version, call.request.queryString(), lite, withSize)
            call.response.header(HttpHeaders.CacheControl, policy)
            call.response.header(HttpHeaders.ETag, "W/\"${snapshot.version}\"")
            snapshot.toPayload(withSize)
        }
    }.doc<LevelPayload>(
        "getLevelsV2",
        "获取关卡数据（v2，内容寻址）",
        "关卡数据（版本化缓存）",
        description = "v 仅用于缓存，不查询历史快照。lite=true 只返回近三个月同步的关卡，withSize=true 附带地图尺寸。\n" +
            " 按 v、lite、withSize 的顺序传参，开关只在启用时写作 true。v 匹配且写法规范时缓存一年，否则缓存 60 秒。\n" +
            " If-None-Match 命中时返回 304，无响应体。",
    ) {
        param<String>("v")
        for (name in listOf("lite", "withSize")) {
            query(name) {
                schema = JsonSchema(type = JsonType.BOOLEAN, default = GenericElement.encodeToElement(Boolean.serializer(), false))
            }
        }
    }
    get("v2/version") {
        call.response.header(HttpHeaders.CacheControl, LevelCachePolicy.SHORT)
        call.success { LevelVersions(v2.snapshot(false).version, v2.snapshot(true).version) }
    }.doc<LevelVersions>(
        "getLevelVersions",
        "获取关卡数据版本号（v2）",
        "关卡数据版本号",
        description = "分别返回完整和精简快照的版本号，供关卡查询的 v 参数使用。",
    )
}
