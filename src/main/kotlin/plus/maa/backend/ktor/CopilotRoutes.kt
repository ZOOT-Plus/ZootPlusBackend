package plus.maa.backend.ktor

import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.util.getOrFail
import plus.maa.backend.controller.request.copilot.CopilotCUDRequest
import plus.maa.backend.controller.request.copilot.CopilotDeleteRequest
import plus.maa.backend.controller.request.copilot.CopilotRatingReq
import plus.maa.backend.controller.response.copilot.CopilotInfo
import plus.maa.backend.controller.response.copilot.CopilotPageInfo
import plus.maa.backend.service.model.CommentStatus
import kotlin.reflect.typeOf

internal fun Route.copilotRoutes() {
    recommendationRoute()
    authenticate("Jwt", optional = true) {
        get("query") {
            val query = call.request.copilotQuery()
            val result = blocking { copilots.queriesCopilot(call.viewerId, query) }
            call.cachedSuccess(result, "private, max-age=3, must-revalidate")
        }.doc<CopilotPageInfo>("queriesCopilot", "分页查询作业，提供登录凭据时查询用户自己的作业", "作业信息") {
            copilotQueryParameters()
        }
        get("get/{id}") {
            val id = call.pathId()
            call.success(blocking { copilots.getCopilotById(call.viewerOrIp, id) ?: throw RequestError("作业不存在", 404) })
        }.doc<CopilotInfo>("getCopilotById", "获取作业", "作业信息") { pathId(text = "作业id") }
        post("rating") {
            val request = call.validate(call.receive<CopilotRatingReq>())
            blocking { copilots.rates(call.viewerOrIp, request) }
            call.success("评分成功")
        }.doc<String>("ratesCopilotOperation", "为作业评分", "评分结果", body = typeOf<CopilotRatingReq>())
        get("ban") {
            val params = call.request.queryParameters
            val id = params.getOrFail<Long>("copilotId")
            val status = params.getOrFail<CommentStatus>("status")
            blocking { copilots.commentStatus(call.userId, id, status) }
            call.success("success")
        }.doc<String>("banComments", "禁用评论区/开启评论区", jwt = true) {
            param<Long>("copilotId", required = true)
            param<CommentStatus>("status", required = true)
        }
    }
    authenticate("Jwt") {
        install(contributorOnly)
        post("upload") {
            val request = call.validate(call.receive<CopilotCUDRequest>())
            call.success(blocking { copilots.upload(call.userId, request) })
        }.doc<Long>("uploadCopilot", "上传作业", "上传作业结果", body = typeOf<CopilotCUDRequest>())
        post("update") {
            val request = call.validate(call.receive<CopilotCUDRequest>())
            call.success(blocking { copilots.update(call.userId, request) })
        }.doc<Unit>("updateCopilot", "更新作业", "更新结果", body = typeOf<CopilotCUDRequest>())
        post("delete") {
            val request = call.receive<CopilotDeleteRequest>()
            call.success(blocking { copilots.delete(call.userId, request.id) })
        }.doc<Unit>("deleteCopilot", "删除作业", "删除作业结果", body = typeOf<CopilotDeleteRequest>())
        get("status") {
            val params = call.request.queryParameters
            blocking { copilots.notificationStatus(call.userId, params.getOrFail<Long>("id"), params.boolean("status")) }
            call.success("success")
        }.doc<String>("modifyStatus", "修改通知状态", "success") { statusParams() }
    }
}
