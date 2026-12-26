package plus.maa.backend.ktor

import io.ktor.http.Parameters
import io.ktor.server.auth.authenticate
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.util.getOrFail
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.common.PageRequest
import plus.maa.backend.common.controller.PagedDTO
import plus.maa.backend.common.controller.toDto
import plus.maa.backend.controller.response.message.SiteMessageInfo
import plus.maa.backend.controller.response.message.UnreadMessageCountInfo
import plus.maa.backend.controller.response.user.FollowStatusInfo
import plus.maa.backend.controller.response.user.MaaUserInfo
import io.ktor.openapi.Parameters as ApiParameters

private fun Parameters.followPage(): PageRequest {
    val page = getOrFail<Int?>("page") ?: 1
    val size = getOrFail<Int?>("size") ?: 10
    if (size <= 0) throw MaaResultException(MaaStatusCode.INVALID_PAGE_SIZE)
    return PageRequest(page.coerceAtLeast(1) - 1, size)
}

private fun ApiParameters.Builder.pagination() {
    param<Int>("page")
    param<Int>("size")
}

internal fun Route.followRoutes() {
    authenticate("Jwt") {
        post("follow/{followUserId}") {
            call.success(blocking { follows.follow(call.userId, call.pathId("followUserId")) })
        }.doc<Unit>("follow", "关注用户", "关注结果") { pathId("followUserId") }
        post("unfollow/{followUserId}") {
            call.success(blocking { follows.unfollow(call.userId, call.pathId("followUserId")) })
        }.doc<Unit>("unfollow", "取消关注", "取消关注结果") { pathId("followUserId") }
        post("special/{followUserId}") {
            val result = blocking {
                follows.setSpecialFollow(call.userId, call.pathId("followUserId"), call.request.queryParameters.boolean("status"))
            }
            call.success(result)
        }.doc<Unit>("specialFollow", "设置特别关注", "设置特别关注结果") {
            pathId("followUserId")
            param<Boolean>("status", required = true)
        }
        get("status/{followUserId}") {
            call.success(blocking { follows.getStatus(call.userId, call.pathId("followUserId")) })
        }.doc<FollowStatusInfo>("getStatus", "查询关注状态", "关注状态") { pathId("followUserId") }
        get("followingList") {
            call.success(blocking { follows.getFollowingList(call.userId, call.request.queryParameters.followPage()).toDto() })
        }.doc<PagedDTO<MaaUserInfo>>("getFollowingList", "获取关注列表", "关注列表") { pagination() }
        get("fansList") {
            call.success(blocking { follows.getFansList(call.userId, call.request.queryParameters.followPage()).toDto() })
        }.doc<PagedDTO<MaaUserInfo>>("getFansList", "获取粉丝列表", "粉丝列表") { pagination() }
    }
}

internal fun Route.messageRoutes() {
    authenticate("Jwt") {
        get("list") {
            val params = call.request.queryParameters
            val result = blocking {
                messages.list(
                    call.userId,
                    params.getOrFail<Int?>("page") ?: 1,
                    params.getOrFail<Int?>("size") ?: 10,
                    params.boolean("unread_only", false),
                )
            }
            call.success(result)
        }.doc<PagedDTO<SiteMessageInfo>>("list", "分页查询站内信", "站内信列表") {
            pagination()
            param<Boolean>("unread_only")
        }
        get("unreadCount") {
            call.success(blocking { messages.unreadCount(call.userId) })
        }.doc<UnreadMessageCountInfo>("unreadCount", "查询未读站内信数量", "未读站内信数量")
        post("read/{id}") {
            call.success(blocking { messages.markRead(call.userId, call.pathId()) })
        }.doc<Boolean>("read", "标记单条站内信已读", "标记结果，true=确实标记成功，false=该消息不存在/已读/不属于当前用户") { pathId() }
        post("readAll") {
            call.success(blocking { messages.markAllRead(call.userId) })
        }.doc<Int>("readAll", "标记全部站内信已读", "本次实际标记已读的条数")
    }
}
