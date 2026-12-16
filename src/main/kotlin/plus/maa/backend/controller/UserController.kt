package plus.maa.backend.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import jakarta.validation.constraints.Max
import org.springframework.http.HttpStatus
import org.springframework.validation.annotation.Validated
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import plus.maa.backend.config.doc.RequireJwt
import plus.maa.backend.config.security.AuthenticationHelper
import plus.maa.backend.controller.request.user.LoginDTO
import plus.maa.backend.controller.request.user.PasswordResetDTO
import plus.maa.backend.controller.request.user.PasswordResetVCodeDTO
import plus.maa.backend.controller.request.user.PasswordUpdateDTO
import plus.maa.backend.controller.request.user.RefreshReq
import plus.maa.backend.controller.request.user.RegisterDTO
import plus.maa.backend.controller.request.user.SendRegistrationTokenDTO
import plus.maa.backend.controller.request.user.UserInfoUpdateDTO
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.MaaResult.Companion.success
import plus.maa.backend.controller.response.user.MaaLoginRsp
import plus.maa.backend.controller.response.user.MaaUserInfo
import plus.maa.backend.service.EmailService
import plus.maa.backend.service.UserService
import io.swagger.v3.oas.annotations.parameters.RequestBody as ApiRequestBody

@Tag(name = "CopilotUser", description = "用户管理")
@RequestMapping("/user")
@Validated
@RestController
class UserController(
    private val userService: UserService,
    private val emailService: EmailService,
    private val helper: AuthenticationHelper,
) {
    @Operation(summary = "修改当前用户密码", description = "根据原密码")
    @ApiResponse(description = "修改密码结果")
    @RequireJwt
    @PostMapping("/update/password")
    fun updatePassword(@RequestBody updateDTO: @Valid PasswordUpdateDTO): MaaResult<Unit> {
        userService.modifyPassword(helper.userId, updateDTO.newPassword, updateDTO.originalPassword)
        return success()
    }

    @Operation(summary = "更新用户详细信息", description = "仅支持修改用户名，去除首尾空白后长度须为 4 至 24 个字符。")
    @ApiRequestBody(description = "新用户名")
    @ApiResponse(description = "更新结果")
    @RequireJwt
    @PostMapping("/update/info")
    fun updateInfo(@RequestBody updateDTO: @Valid UserInfoUpdateDTO): MaaResult<Unit> {
        userService.updateUserInfo(helper.userId, updateDTO)
        return success()
    }

    @PostMapping("/password/reset")
    @Operation(summary = "重置密码", description = "使用已注册邮箱收到的验证码重置密码。")
    @ApiRequestBody(description = "邮箱、验证码和新密码")
    @ApiResponse(description = "重置密码结果")
    fun passwordReset(@RequestBody passwordResetDTO: @Valid PasswordResetDTO): MaaResult<Unit> {
        userService.checkUserExistByEmail(passwordResetDTO.email)
        userService.modifyPasswordByActiveCode(passwordResetDTO)
        return success()
    }

    @PostMapping("/password/reset_request")
    @Operation(summary = "发送用于重置密码的验证码", description = "仅向已注册的邮箱发送验证码。")
    @ApiResponse(description = "验证码发送结果")
    fun passwordResetRequest(@RequestBody passwordResetVCodeDTO: @Valid PasswordResetVCodeDTO): MaaResult<Unit> {
        userService.checkUserExistByEmail(passwordResetVCodeDTO.email)
        emailService.sendVCode(passwordResetVCodeDTO.email)
        return success()
    }

    @PostMapping("/refresh")
    @Operation(summary = "刷新token", description = "使用请求体中的刷新令牌换取访问令牌。下次刷新应使用本次响应中的刷新令牌。")
    @ApiRequestBody(description = "登录或上次刷新时返回的刷新令牌")
    @ApiResponse(description = "刷新token结果")
    fun refresh(@RequestBody request: RefreshReq): MaaResult<MaaLoginRsp> {
        val res = userService.refreshToken(request.refreshToken)
        return success(res)
    }

    @PostMapping("/register")
    @Operation(summary = "用户注册", description = "用户名去除首尾空白后长度须为 4 至 24 个字符。")
    @ApiRequestBody(description = "用户名、邮箱、密码和注册验证码")
    @ApiResponse(description = "注册结果")
    fun register(@RequestBody user: @Valid RegisterDTO): MaaResult<MaaUserInfo> = success(userService.register(user))

    @PostMapping("/sendRegistrationToken")
    @Operation(summary = "注册时发送验证码", description = "仅向未注册的邮箱发送验证码。")
    @ApiResponse(description = "发送验证码结果", responseCode = "204")
    fun sendRegistrationToken(@RequestBody regDTO: @Valid SendRegistrationTokenDTO): MaaResult<Unit> {
        userService.sendRegistrationToken(regDTO)
        return success()
    }

    @PostMapping("/login")
    @Operation(summary = "用户登录", description = "登录成功后返回访问令牌、刷新令牌和用户信息。")
    @ApiRequestBody(description = "邮箱和密码")
    @ApiResponse(description = "登录结果")
    fun login(@RequestBody user: @Valid LoginDTO): MaaResult<MaaLoginRsp> = success("登陆成功", userService.login(user))

    @GetMapping("/me")
    @Operation(summary = "获取当前登录用户信息", description = "需登录。用户不存在时，响应体中的 status_code 为 404。")
    @ApiResponse(description = "当前用户详情信息")
    @RequireJwt
    fun getMe(): MaaResult<MaaUserInfo> {
        return success(userService.getMe(helper.userId))
    }

    @GetMapping("/info")
    @Operation(summary = "查询用户信息", description = "登录后查询会附带关注关系和特别关注状态。")
    @ApiResponse(responseCode = "200", description = "用户详情信息")
    @ApiResponse(responseCode = "404", content = [Content()])
    fun getUserInfo(@RequestParam userId: String): MaaResult<MaaUserInfo> {
        val targetId = userId.toLongOrNull()
            ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid user ID")
        val currentUserId = helper.obtainUserId()?.toLongOrNull()
        return success(userService.getWithRelation(targetId, currentUserId))
    }

    @GetMapping("/batch")
    @Operation(summary = "批量获取用户信息", description = "每次最多查询 50 个 ID，按传入顺序返回，跳过不存在的用户。")
    @ApiResponse(description = "用户信息列表")
    fun getBatchUserInfo(@RequestParam ids: List<Long>): MaaResult<List<MaaUserInfo>> {
        if (ids.size > 50) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "单次查询用户量不能超过50")
        }
        if (ids.isEmpty()) {
            return success(emptyList())
        }
        val currentUserId = helper.obtainUserId()?.toLongOrNull()
        return success(userService.getBatchUserInfos(ids, currentUserId))
    }

    @GetMapping("/search")
    @Operation(summary = "用户模糊搜索", description = "按用户名子串匹配，% 和 _ 按字面处理。页码从 1 开始，每页最多 50 条。")
    @ApiResponse(description = "模糊搜索匹配结果")
    fun searchUsers(
        @RequestParam userName: String,
        @RequestParam page: Int = 1,
        @Max(50, message = "查询用户量不能超过50") @RequestParam size: Int = 10,
    ): MaaResult<List<MaaUserInfo>> {
        val result = userService.search(userName, (page - 1) * size, size)
        return success(result.map(::MaaUserInfo))
    }
}
