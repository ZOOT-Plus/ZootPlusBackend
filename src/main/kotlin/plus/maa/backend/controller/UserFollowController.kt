package plus.maa.backend.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.PageRequest
import plus.maa.backend.common.controller.PagedDTO
import plus.maa.backend.common.controller.toDto
import plus.maa.backend.config.doc.RequireJwt
import plus.maa.backend.config.security.AuthenticationHelper
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.MaaResult.Companion.success
import plus.maa.backend.controller.response.user.FollowStatusInfo
import plus.maa.backend.controller.response.user.MaaUserInfo
import plus.maa.backend.service.follow.UserFollowService

@RestController
@RequestMapping("/follow")
@Tag(name = "UserFollow", description = "用户关注管理接口")
class UserFollowController(
    private val userFollowService: UserFollowService,
    private val helper: AuthenticationHelper,
) {

    @Operation(summary = "关注用户")
    @ApiResponse(description = "关注结果")
    @RequireJwt
    @PostMapping("/follow/{followUserId}")
    fun follow(@PathVariable followUserId: Long): MaaResult<Unit> = success(
        userFollowService.follow(helper.userId, followUserId),
    )

    @Operation(summary = "取消关注")
    @ApiResponse(description = "取消关注结果")
    @RequireJwt
    @PostMapping("/unfollow/{followUserId}")
    fun unfollow(@PathVariable followUserId: Long): MaaResult<Unit> = success(
        userFollowService.unfollow(helper.userId, followUserId),
    )

    @Operation(summary = "设置特别关注")
    @ApiResponse(description = "设置特别关注结果")
    @RequireJwt
    @PostMapping("/special/{followUserId}")
    fun specialFollow(@PathVariable followUserId: Long, @RequestParam status: Boolean): MaaResult<Unit> = success(
        userFollowService.setSpecialFollow(helper.userId, followUserId, status),
    )

    @Operation(summary = "查询关注状态")
    @ApiResponse(description = "关注状态")
    @RequireJwt
    @GetMapping("/status/{followUserId}")
    fun getStatus(@PathVariable followUserId: Long): MaaResult<FollowStatusInfo> =
        success(userFollowService.getStatus(helper.userId, followUserId))

    private fun pageRequest(page: Int, size: Int): PageRequest {
        if (size <= 0) throw MaaResultException(MaaStatusCode.INVALID_PAGE_SIZE)
        return PageRequest(page.coerceAtLeast(1) - 1, size)
    }

    @Operation(summary = "获取关注列表")
    @ApiResponse(description = "关注列表")
    @RequireJwt
    @GetMapping("/followingList")
    fun getFollowingList(@RequestParam page: Int = 1, @RequestParam size: Int = 10): MaaResult<PagedDTO<MaaUserInfo>> {
        val request = pageRequest(page, size)
        return success(userFollowService.getFollowingList(helper.userId, request).toDto())
    }

    @Operation(summary = "获取粉丝列表")
    @ApiResponse(description = "粉丝列表")
    @RequireJwt
    @GetMapping("/fansList")
    fun getFansList(@RequestParam page: Int = 1, @RequestParam size: Int = 10): MaaResult<PagedDTO<MaaUserInfo>> {
        val request = pageRequest(page, size)
        return success(userFollowService.getFansList(helper.userId, request).toDto())
    }
}
