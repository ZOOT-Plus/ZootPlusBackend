package plus.maa.backend.handler

import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.controller.response.MaaResult

// 旧客户端区分 HTTP 401 和正文 status_code=401，不能用业务码直接设置 HTTP 状态。
fun MaaStatusCode.legacyFailure(message: String? = this.message): MaaResult<Nothing> {
    val legacyMessage = when (this) {
        MaaStatusCode.USER_PROFILE_NOT_FOUND -> "404 NOT_FOUND"
        MaaStatusCode.INVALID_RECOMMENDATION_FILTER -> "400 BAD_REQUEST \"$message\""
        MaaStatusCode.BACKUP_UNAVAILABLE -> "409 CONFLICT \"$message\""
        else -> message
    }
    return MaaResult.fail(code, legacyMessage)
}
