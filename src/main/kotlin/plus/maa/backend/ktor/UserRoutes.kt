package plus.maa.backend.ktor

import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.auth.authenticate
import io.ktor.server.plugins.MissingRequestParameterException
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.util.getOrFail
import plus.maa.backend.controller.request.user.LoginDTO
import plus.maa.backend.controller.request.user.PasswordResetDTO
import plus.maa.backend.controller.request.user.PasswordResetVCodeDTO
import plus.maa.backend.controller.request.user.PasswordUpdateDTO
import plus.maa.backend.controller.request.user.RefreshReq
import plus.maa.backend.controller.request.user.RegisterDTO
import plus.maa.backend.controller.request.user.SendRegistrationTokenDTO
import plus.maa.backend.controller.request.user.UserInfoUpdateDTO
import plus.maa.backend.controller.response.user.MaaLoginRsp
import plus.maa.backend.controller.response.user.MaaUserInfo
import kotlin.reflect.typeOf

private val anonymousOnly = createRouteScopedPlugin("AnonymousOnly") {
    on(AuthenticationChecked) { if (it.viewerId != null) throw Forbidden() }
}

internal fun Route.userRoutes() {
    authenticate("Jwt", optional = true) {
        install(anonymousOnly)
        post("login") {
            val request = call.receive<LoginDTO>()
            call.success(blocking { users.login(request) }, "登陆成功")
        }.doc<MaaLoginRsp>(
            "login",
            "用户登录",
            "登录结果",
            description = "登录成功后返回访问令牌、刷新令牌和用户信息。",
            jwt = false,
            body = typeOf<LoginDTO>(),
            bodyDescription = "邮箱和密码",
        )
        post("register") {
            val request = call.receive<RegisterDTO>()
            call.success(blocking { users.register(request) })
        }.doc<MaaUserInfo>(
            "register",
            "用户注册",
            "注册结果",
            description = "用户名去除首尾空白后长度须为 4 至 24 个字符。",
            jwt = false,
            body = typeOf<RegisterDTO>(),
            bodyDescription = "用户名、邮箱、密码和注册验证码",
        )
        post("sendRegistrationToken") {
            val request = call.receive<SendRegistrationTokenDTO>()
            call.success(blocking { users.sendRegistrationToken(request) })
        }.doc<Unit>(
            "sendRegistrationToken",
            "注册时发送验证码",
            "发送验证码结果",
            description = "仅向未注册的邮箱发送验证码。",
            jwt = false,
            body = typeOf<SendRegistrationTokenDTO>(),
        )
    }
    authenticate("Jwt", optional = true) {
        get("info") {
            val id = call.request.queryParameters.getOrFail<Long>("userId")
            call.success(blocking { users.getWithRelation(id, call.viewerId) })
        }.doc<MaaUserInfo>(
            "getUserInfo",
            "查询用户信息",
            "用户详情信息",
            description = "登录后查询会附带关注关系和特别关注状态。用户不存在时，响应体中的 status_code 为 404。",
        ) { param<String>("userId", required = true) }
    }

    post("refresh") {
        val request = call.receive<RefreshReq>()
        call.success(blocking { users.refreshToken(request.refreshToken) })
    }.doc<MaaLoginRsp>(
        "refresh",
        "刷新token",
        "刷新token结果",
        description = "使用请求体中的刷新令牌换取访问令牌。下次刷新应使用本次响应中的刷新令牌。",
        body = typeOf<RefreshReq>(),
        bodyDescription = "登录或上次刷新时返回的刷新令牌",
    )
    post("password/reset") {
        val request = call.receive<PasswordResetDTO>()
        val result = blocking {
            users.checkUserExistByEmail(request.email)
            users.modifyPasswordByActiveCode(request)
        }
        call.success(result)
    }.doc<Unit>(
        "passwordReset",
        "重置密码",
        "重置密码结果",
        description = "使用已注册邮箱收到的验证码重置密码。",
        body = typeOf<PasswordResetDTO>(),
        bodyDescription = "邮箱、验证码和新密码",
    )
    post("password/reset_request") {
        val request = call.receive<PasswordResetVCodeDTO>()
        val result = blocking {
            users.checkUserExistByEmail(request.email)
            email.sendVCode(request.email)
        }
        call.success(result)
    }.doc<Unit>(
        "passwordResetRequest",
        "发送用于重置密码的验证码",
        "验证码发送结果",
        description = "仅向已注册的邮箱发送验证码。",
        body = typeOf<PasswordResetVCodeDTO>(),
    )
    get("search") {
        val params = call.request.queryParameters
        val name = params.getOrFail("userName")
        val page = params.getOrFail<Int?>("page") ?: 1
        val size = params.getOrFail<Int?>("size") ?: 10
        if (size > 50) throw RequestError("查询用户量不能超过50")
        call.success(blocking { users.search(name, (page - 1) * size, size).map(::MaaUserInfo) })
    }.doc<List<MaaUserInfo>>(
        "searchUsers",
        "用户模糊搜索",
        "模糊搜索匹配结果",
        description = "按用户名子串匹配，% 和 _ 按字面处理。页码从 1 开始，每页最多 50 条。",
    ) {
        param<String>("userName", required = true)
        param<Int>("page")
        param<Int>("size", max = 50)
    }

    authenticate("Jwt") {
        get("me") {
            call.success(blocking { users.getProfile(call.userId) })
        }.doc<MaaUserInfo>(
            "getMe",
            "获取当前登录用户信息",
            "当前用户详情信息",
            description = "需登录。用户不存在时，响应体中的 status_code 为 404。",
        )
        get("batch") {
            val ids = call.request.queryParameters.ids("ids") ?: throw MissingRequestParameterException("ids")
            if (ids.size > 50) throw RequestError("单次查询用户量不能超过50")
            call.success(blocking { users.getBatchUserInfos(ids, call.userId) })
        }.doc<List<MaaUserInfo>>(
            "getBatchUserInfo",
            "批量获取用户信息",
            "用户信息列表",
            description = "每次最多查询 50 个 ID，按传入顺序返回，跳过不存在的用户。",
        ) { param<List<Long>>("ids", required = true) }
        post("update/password") {
            val request = call.receive<PasswordUpdateDTO>()
            call.success(blocking { users.modifyPassword(call.userId, request.newPassword, request.originalPassword) })
        }.doc<Unit>("updatePassword", "修改当前用户密码", "修改密码结果", description = "根据原密码", body = typeOf<PasswordUpdateDTO>())
        post("update/info") {
            val request = call.receive<UserInfoUpdateDTO>()
            call.success(blocking { users.updateUserInfo(call.userId, request) })
        }.doc<Unit>(
            "updateInfo",
            "更新用户详细信息",
            "更新结果",
            description = "仅支持修改用户名，去除首尾空白后长度须为 4 至 24 个字符。",
            body = typeOf<UserInfoUpdateDTO>(),
            bodyDescription = "新用户名",
        )
    }
}
