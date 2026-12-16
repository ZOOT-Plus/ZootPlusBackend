package plus.maa.backend.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.request.ServletWebRequest
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.MaaResult.Companion.success
import plus.maa.backend.controller.response.copilot.ArkLevelInfo
import plus.maa.backend.controller.response.copilot.LevelPayload
import plus.maa.backend.controller.response.copilot.LevelVersions
import plus.maa.backend.service.level.ArkLevelService
import plus.maa.backend.service.level.ArkLevelV2Service
import plus.maa.backend.service.level.LevelCachePolicy

@RestController
@Tag(name = "ArkLevelController", description = "关卡数据管理接口")
class ArkLevelController(
    private val arkLevelService: ArkLevelService,
    private val arkLevelV2Service: ArkLevelV2Service,
    private val request: HttpServletRequest,
    private val response: HttpServletResponse,
) {
    @GetMapping("/arknights/level")
    @ApiResponse(description = "关卡数据")
    @Operation(summary = "获取关卡数据")
    fun getLevels(): MaaResult<List<ArkLevelInfo>> = success(arkLevelService.arkLevelInfos)

    @GetMapping("/arknights/level/v2")
    @ApiResponse(description = "关卡数据（版本化缓存）")
    @Operation(
        summary = "获取关卡数据（v2，内容寻址）",
        description = "v 仅用于缓存，不查询历史快照。lite=true 只返回近三个月同步的关卡，withSize=true 附带地图尺寸。\n" +
            " 按 v、lite、withSize 的顺序传参，开关只在启用时写作 true。v 匹配且写法规范时缓存一年，否则缓存 60 秒。\n" +
            " If-None-Match 命中时返回 304，无响应体。",
    )
    fun getLevelsV2(
        @RequestParam(required = false) v: String?,
        @RequestParam(defaultValue = "false") lite: Boolean,
        @RequestParam(defaultValue = "false") withSize: Boolean,
    ): MaaResult<LevelPayload>? {
        val payload = arkLevelV2Service.snapshot(lite).toPayload(withSize)
        response.setHeader(
            HttpHeaders.CACHE_CONTROL,
            LevelCachePolicy.cacheControl(v, payload.version, request.queryString, lite, withSize),
        )
        // 同一快照可能使用不同的压缩编码，因此使用弱 ETag。
        val notModified = ServletWebRequest(request, response).checkNotModified("W/\"${payload.version}\"")
        if (notModified) return null
        return success(payload)
    }

    @GetMapping("/arknights/level/v2/version")
    @ApiResponse(description = "关卡数据版本号")
    @Operation(summary = "获取关卡数据版本号（v2）", description = "分别返回完整和精简快照的版本号，供关卡查询的 v 参数使用。")
    fun getLevelVersions(): MaaResult<LevelVersions> {
        response.setHeader(HttpHeaders.CACHE_CONTROL, LevelCachePolicy.SHORT)
        return success(
            LevelVersions(
                full = arkLevelV2Service.snapshot(lite = false).version,
                lite = arkLevelV2Service.snapshot(lite = true).version,
            ),
        )
    }
}
