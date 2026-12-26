package plus.maa.backend.ktor

import io.ktor.server.request.ApplicationRequest
import io.ktor.server.util.getOrFail
import plus.maa.backend.controller.request.copilot.CopilotQueriesRequest
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType

internal fun ApplicationRequest.copilotQuery(): CopilotQueriesRequest {
    val params = queryParameters
    val defaults = CopilotQueriesRequest()
    return CopilotQueriesRequest(
        page = params.getOrFail<Int?>("page") ?: defaults.page,
        limit = params.getOrFail<Int?>("limit") ?: defaults.limit,
        levelKeyword = params["levelKeyword"] ?: params["level_keyword"],
        operator = params["operator"],
        content = params["content"],
        document = params["document"],
        uploaderId = params["uploaderId"] ?: params["uploader_id"],
        desc = params.boolean("desc", defaults.desc),
        orderBy = params["orderBy"] ?: params["order_by"],
        language = params["language"],
        copilotIds = params.ids("copilotIds") ?: params.ids("copilot_ids"),
        status = params.getOrFail<CopilotSetStatus?>("status"),
        type = params.getOrFail<CopilotType?>("type"),
        onlyFollowing = params.boolean("onlyFollowing", defaults.onlyFollowing),
    )
}
