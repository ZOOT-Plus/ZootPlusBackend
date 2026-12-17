package plus.maa.backend.handler

import org.springframework.http.HttpStatus
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.controller.response.MaaResult

internal val MaaStatusCode.httpStatus: HttpStatus
    get() = when (this) {
        MaaStatusCode.AUTHENTICATION_REQUIRED, MaaStatusCode.INVALID_CREDENTIALS,
        MaaStatusCode.INVALID_REFRESH_TOKEN, MaaStatusCode.EXPIRED_REFRESH_TOKEN,
        MaaStatusCode.INVALID_VERIFICATION_CODE,
        -> HttpStatus.UNAUTHORIZED

        MaaStatusCode.ACCESS_DENIED, MaaStatusCode.MAA_USER_NOT_ENABLED,
        MaaStatusCode.COPILOT_EDIT_DENIED, MaaStatusCode.COPILOT_SET_DENIED,
        MaaStatusCode.COMMENTS_DISABLED, MaaStatusCode.COMMENT_DELETE_DENIED,
        MaaStatusCode.COMMENT_PIN_DENIED, MaaStatusCode.COMMENT_EDIT_DENIED,
        -> HttpStatus.FORBIDDEN

        MaaStatusCode.MAA_USER_NOT_FOUND, MaaStatusCode.USER_PROFILE_NOT_FOUND,
        MaaStatusCode.COPILOT_NOT_FOUND, MaaStatusCode.COPILOT_SET_NOT_FOUND,
        MaaStatusCode.COMMENT_NOT_FOUND, MaaStatusCode.FOLLOW_TARGET_NOT_FOUND,
        -> HttpStatus.NOT_FOUND

        MaaStatusCode.MAA_USER_EXISTS, MaaStatusCode.USERNAME_TAKEN,
        MaaStatusCode.BACKUP_UNAVAILABLE,
        -> HttpStatus.CONFLICT

        MaaStatusCode.VERIFICATION_CODE_COOLDOWN, MaaStatusCode.PASSWORD_CHANGE_COOLDOWN -> HttpStatus.TOO_MANY_REQUESTS

        MaaStatusCode.EMAIL_UNAVAILABLE, MaaStatusCode.RECOMMENDATIONS_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE

        MaaStatusCode.TEMPLATE_LOAD_FAILED, MaaStatusCode.TEMPLATE_RENDER_FAILED -> HttpStatus.INTERNAL_SERVER_ERROR

        MaaStatusCode.MAA_ACTIVE_ERROR, MaaStatusCode.MAA_REGISTRATION_CODE_NOT_FOUND,
        MaaStatusCode.INVALID_PAGE_SIZE, MaaStatusCode.INVALID_USERNAME, MaaStatusCode.ORIGINAL_PASSWORD_REQUIRED,
        MaaStatusCode.ORIGINAL_PASSWORD_INCORRECT, MaaStatusCode.PASSWORD_TOO_LONG, MaaStatusCode.SELF_FOLLOW,
        MaaStatusCode.FOLLOW_REQUIRED, MaaStatusCode.COPILOT_PARSE_FAILED,
        MaaStatusCode.COPILOT_TYPE_CHANGE, MaaStatusCode.COPILOT_SET_LIMIT,
        MaaStatusCode.COPILOT_ID_REQUIRED, MaaStatusCode.COMMENT_TOO_LONG, MaaStatusCode.SENSITIVE_WORD,
        MaaStatusCode.INVALID_RECOMMENDATION_FILTER,
        -> HttpStatus.BAD_REQUEST
    }

// 旧客户端区分 HTTP 401 和正文 status_code=401，不能用业务码直接设置 HTTP 状态。
internal fun MaaStatusCode.legacyFailure(message: String? = this.message): MaaResult<Nothing> {
    val legacyMessage = when (this) {
        MaaStatusCode.USER_PROFILE_NOT_FOUND -> httpStatus.toString()
        MaaStatusCode.INVALID_RECOMMENDATION_FILTER, MaaStatusCode.BACKUP_UNAVAILABLE -> "$httpStatus \"$message\""
        else -> message
    }
    return MaaResult.fail(code, legacyMessage)
}
