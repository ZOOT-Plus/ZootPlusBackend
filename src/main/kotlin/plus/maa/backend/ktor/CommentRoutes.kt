package plus.maa.backend.ktor

import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.util.getOrFail
import plus.maa.backend.controller.request.comments.CommentsAddDTO
import plus.maa.backend.controller.request.comments.CommentsDeleteDTO
import plus.maa.backend.controller.request.comments.CommentsQueriesDTO
import plus.maa.backend.controller.request.comments.CommentsRatingDTO
import plus.maa.backend.controller.request.comments.CommentsToppingDTO
import plus.maa.backend.controller.response.comments.CommentsAreaInfo
import kotlin.reflect.typeOf

internal fun Route.commentRoutes() {
    authenticate("Jwt", optional = true) {
        get("query") {
            val params = call.request.queryParameters
            val defaults = CommentsQueriesDTO(params.getOrFail<Long>("copilotId"))
            val query = defaults.copy(
                page = params.getOrFail<Int?>("page") ?: defaults.page,
                limit = params.getOrFail<Int?>("limit") ?: defaults.limit,
                desc = params.boolean("desc", defaults.desc),
                orderBy = params["orderBy"],
                justSeeId = params.getOrFail<Long?>("justSeeId"),
            )
            call.success(blocking { comments.queriesCommentsArea(call.viewerOrIp, query) })
        }.doc<CommentsAreaInfo>("queriesCommentsArea", "分页查询评论，按登录账号或匿名 IP 返回当前用户的赞踩状态", "评论区信息") {
            param<Long>("copilotId", required = true)
            param<Int>("page")
            param<Int>("limit", max = 50)
            param<Boolean>("desc")
            param<String>("orderBy")
            param<Long>("justSeeId")
        }
        post("rating") {
            val request = call.receive<CommentsRatingDTO>()
            blocking { comments.rates(call.viewerOrIp, request) }
            call.success("成功")
        }.doc<String>("ratesComments", "为评论点赞", "点赞结果", body = typeOf<CommentsRatingDTO>())
    }
    authenticate("Jwt") {
        post("topping") {
            val request = call.receive<CommentsToppingDTO>()
            blocking { comments.topping(call.userId, request) }
            call.success("成功")
        }.doc<String>("toppingComments", "为评论置顶/取消置顶", "置顶/取消置顶结果", body = typeOf<CommentsToppingDTO>())
    }
    authenticate("Jwt") {
        install(contributorOnly)
        post("add") {
            val request = call.receive<CommentsAddDTO>()
            blocking { comments.addComments(call.userId, request) }
            call.success("评论成功")
        }.doc<String>("sendComments", "发送评论", "发送评论结果", body = typeOf<CommentsAddDTO>())
        post("delete") {
            val request = call.receive<CommentsDeleteDTO>()
            blocking { comments.deleteComments(call.userId, request.commentId) }
            call.success("评论已删除")
        }.doc<String>("deleteComments", "删除评论", "评论删除结果", body = typeOf<CommentsDeleteDTO>())
        get("status") {
            val params = call.request.queryParameters
            blocking { comments.notificationStatus(call.userId, params.getOrFail<Long>("id"), params.boolean("status")) }
            call.success("success")
        }.doc<String>("modifyStatus_1", "设置通知接收状态") { statusParams() }
    }
}
