package plus.maa.backend.ktor

import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import plus.maa.backend.service.UserBanResult
import plus.maa.backend.service.jwt.JwtIdentity
import plus.maa.backend.service.model.UserRole
import kotlin.reflect.typeOf

@Serializable
data class UserBanRequest(val reason: String)

internal fun Route.adminRoutes() {
    authenticate("Jwt") {
        post("users/{id}/ban") {
            if (UserRole.ADMIN.name !in call.principal<JwtIdentity>()!!.authorities) throw Forbidden()
            val target = call.pathId()
            val request = call.receive<UserBanRequest>()
            call.success(blocking { moderation.ban(call.userId, target, request.reason) })
        }.doc<UserBanResult>("banUser", "封禁用户并软删除其作业和作业集", body = typeOf<UserBanRequest>()) { pathId(text = "用户 ID") }
        post("users/{id}/unban") {
            if (UserRole.ADMIN.name !in call.principal<JwtIdentity>()!!.authorities) throw Forbidden()
            val target = call.pathId()
            call.success(blocking { moderation.unban(call.userId, target) })
        }.doc<UserBanResult>("unbanUser", "解封用户并恢复本次封禁删除的内容") { pathId(text = "用户 ID") }
    }
}
