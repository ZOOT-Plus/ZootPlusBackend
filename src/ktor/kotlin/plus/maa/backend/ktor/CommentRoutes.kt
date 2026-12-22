package plus.maa.backend.ktor

import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import plus.maa.backend.controller.request.comments.CommentsAddDTO
import plus.maa.backend.controller.request.comments.CommentsDeleteDTO
import plus.maa.backend.controller.request.comments.CommentsQueriesDTO
import plus.maa.backend.controller.request.comments.CommentsRatingDTO
import plus.maa.backend.controller.request.comments.CommentsToppingDTO
import plus.maa.backend.controller.response.comments.CommentsAreaInfo
import kotlin.reflect.typeOf

internal fun Route.commentRoutes() {
    get("query") {
        val values = call.request.queryValues()
        val raw = values["copilotId"]?.first() ?: conversionFailure(
            "long",
            "Failed to convert from type [null] to type [@jakarta.validation.constraints.NotNull long] for value [null]",
            "null",
        )
        val defaults = CommentsQueriesDTO(raw.number() ?: conversionFailure("long", "For input string: \"$raw\""))
        val query = defaults.copy(
            page = values["page"]?.intValue() ?: defaults.page,
            limit = values["limit"]?.intValue() ?: defaults.limit,
            desc = values["desc"]?.first()?.booleanValue() ?: defaults.desc,
            orderBy = values["orderBy"]?.first(),
            justSeeId = values["justSeeId"]?.first()?.takeUnless { it.isEmpty() }?.let {
                it.number() ?: conversionFailure("java.lang.Long", "For input string: \"$it\"")
            },
        )
        call.success { comments.queriesCommentsArea(query) }
    }.doc<CommentsAreaInfo>("queriesCommentsArea", "分页查询评论", "评论区信息") {
        param<Long>("copilotId", required = true)
        param<Int>("page")
        param<Int>("limit", max = 50)
        param<Boolean>("desc")
        param<String>("orderBy")
        param<Long>("justSeeId")
    }
    authenticate("Jwt", optional = true) {
        post("rating") {
            val request = call.receive<CommentsRatingDTO>()
            call.success {
                comments.rates(call.viewerOrIp, request)
                "成功"
            }
        }.doc<String>("ratesComments", "为评论点赞", "点赞结果", body = typeOf<CommentsRatingDTO>(), jwt = true)
    }
    authenticate("Jwt") {
        post("add") {
            call.requireContributor()
            val request = call.receive<CommentsAddDTO>()
            call.success {
                comments.addComments(call.userId, request)
                "评论成功"
            }
        }.doc<String>("sendComments", "发送评论", "发送评论结果", body = typeOf<CommentsAddDTO>())
        post("delete") {
            call.requireContributor()
            val request = call.receive<CommentsDeleteDTO>()
            call.success {
                comments.deleteComments(call.userId, request.commentId)
                "评论已删除"
            }
        }.doc<String>("deleteComments", "删除评论", "评论删除结果", body = typeOf<CommentsDeleteDTO>())
        post("topping") {
            val request = call.receive<CommentsToppingDTO>()
            call.success {
                comments.topping(call.userId, request)
                "成功"
            }
        }.doc<String>("toppingComments", "为评论置顶/取消置顶", "置顶/取消置顶结果", body = typeOf<CommentsToppingDTO>())
        get("status") {
            call.requireContributor()
            val params = call.params
            call.success {
                comments.notificationStatus(call.userId, params.long("id"), params.boolean("status"))
                "success"
            }
        }.doc<String>("modifyStatus_1", "设置通知接收状态", status = 200) { statusParams() }
    }
}
