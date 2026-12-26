package plus.maa.backend.ktor

import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.util.getOrFail
import plus.maa.backend.common.controller.PagedDTO
import plus.maa.backend.controller.request.CommonIdReq
import plus.maa.backend.controller.request.copilotset.CopilotSetCreateReq
import plus.maa.backend.controller.request.copilotset.CopilotSetModCopilotsReq
import plus.maa.backend.controller.request.copilotset.CopilotSetQuery
import plus.maa.backend.controller.request.copilotset.CopilotSetUpdateReq
import plus.maa.backend.controller.response.copilotset.CopilotSetListRes
import plus.maa.backend.controller.response.copilotset.CopilotSetRes
import kotlin.reflect.typeOf

internal fun Route.setRoutes() {
    authenticate("Jwt", optional = true) {
        post("query") {
            val request = call.receive<CopilotSetQuery>()
            call.success(blocking { sets.query(request, call.viewerId) })
        }.doc<PagedDTO<CopilotSetListRes>>("querySets", "查询作业集列表", "作业集id", body = typeOf<CopilotSetQuery>())
        get("get") {
            val id = call.request.queryParameters.getOrFail<Long>("id")
            call.success(blocking { sets.get(id, call.viewerOrIp) })
        }.doc<CopilotSetRes>("getSet", "查询作业集详情", "作业集详情") { param<Long>("id", required = true, description = "作业集id") }
    }
    authenticate("Jwt") {
        post("create") {
            val request = call.receive<CopilotSetCreateReq>()
            call.success(blocking { sets.create(request, call.userId) })
        }.doc<Long>("createSet", "创建作业集", "作业集id", body = typeOf<CopilotSetCreateReq>())
        post("add") {
            val request = call.receive<CopilotSetModCopilotsReq>()
            call.success(blocking { sets.addCopilotIds(request, call.userId) })
        }.doc<Unit>("addCopilotIds", "添加作业集作业列表", body = typeOf<CopilotSetModCopilotsReq>())
        post("remove") {
            val request = call.receive<CopilotSetModCopilotsReq>()
            call.success(blocking { sets.removeCopilotIds(request, call.userId) })
        }.doc<Unit>("removeCopilotIds", "添加作业集作业列表", body = typeOf<CopilotSetModCopilotsReq>())
        post("update") {
            val request = call.receive<CopilotSetUpdateReq>()
            call.success(blocking { sets.update(request, call.userId) })
        }.doc<Unit>("updateCopilotSet", "更新作业集信息", body = typeOf<CopilotSetUpdateReq>())
        post("delete") {
            val request = call.receive<CommonIdReq<Long>>()
            call.success(blocking { sets.delete(request.id, call.userId) })
        }.doc<Unit>("deleteCopilotSet", "删除作业集", body = typeOf<CommonIdReq<Long>>())
    }
}
