package plus.maa.backend.handler

import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.ConstraintViolationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonDecodingException
import org.springframework.http.HttpStatus
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.multipart.MultipartException
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.servlet.NoHandlerFoundException
import org.springframework.web.servlet.resource.NoResourceFoundException
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.controller.response.MaaResult
import plus.maa.backend.controller.response.MaaResult.Companion.fail

private val log = KotlinLogging.logger { }

@RestControllerAdvice
class GlobalExceptionHandler {
    @OptIn(ExperimentalSerializationApi::class)
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun unreadableRequestBody(e: HttpMessageNotReadableException, request: HttpServletRequest): MaaResult<Unit> {
        val cause = e.cause
        if (cause is JsonDecodingException) {
            log.warn { "${request.method} ${request.requestURI}: path=${cause.path} offset=${cause.offset} ${cause.shortMessage}" }
        }
        return fail(400, "请求体格式错误")
    }

    @ExceptionHandler(MissingServletRequestParameterException::class)
    fun missingServletRequestParameterException(e: MissingServletRequestParameterException, request: HttpServletRequest): MaaResult<Unit> {
        log.warn { "请求参数缺失: ${request.requestURI} ${e.parameterName}" }
        return fail(400, String.format("请求参数缺失:%s", e.parameterName))
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun methodArgumentTypeMismatchException(e: MethodArgumentTypeMismatchException, request: HttpServletRequest): MaaResult<Unit> {
        log.warn { "参数类型不匹配: ${request.requestURI} ${e.name}" }
        return fail(400, String.format("参数类型不匹配:%s", e.message))
    }

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun methodArgumentNotValidException(e: MethodArgumentNotValidException): MaaResult<Unit> {
        val fieldError = e.bindingResult.fieldError
        if (fieldError != null) {
            return fail(400, String.format("参数校验错误: %s", fieldError.defaultMessage))
        }
        return fail(400, String.format("参数校验错误: %s", e.message))
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    @ExceptionHandler(NoHandlerFoundException::class)
    fun noHandlerFoundExceptionHandler(e: NoHandlerFoundException): MaaResult<Unit> {
        log.warn(e) { "请求地址不存在" }
        return fail(404, String.format("请求地址 %s 不存在", e.requestURL))
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    @ExceptionHandler(NoResourceFoundException::class)
    fun handleNoResourceFoundException(e: NoResourceFoundException): MaaResult<Unit> {
        log.warn(e) { "请求资源不存在" }
        return fail(404, String.format("请求资源 %s 不存在", e.resourcePath))
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException::class)
    fun httpRequestMethodNotSupportedExceptionHandler(
        e: HttpRequestMethodNotSupportedException,
        request: HttpServletRequest,
    ): MaaResult<Unit> {
        log.warn { "请求方式错误, method: ${request.method} url: ${request.requestURL}" }
        return fail(405, String.format("请求方法不正确:%s", e.message))
    }

    @ExceptionHandler(ConstraintViolationException::class)
    fun constraintViolationHandler(e: ConstraintViolationException): MaaResult<Unit> {
        return fail(HttpStatus.BAD_REQUEST.value(), e.message)
    }

    @ExceptionHandler(MaaResultException::class)
    fun maaResultExceptionHandler(e: MaaResultException): MaaResult<Unit> {
        val cause = e.cause
        if (cause != null && e.status.httpStatus.is5xxServerError) {
            log.error { "${e.status}: ${cause.safeTrace()}" }
        }
        return e.status.legacyFailure(e.message)
    }

    @ExceptionHandler(AuthenticationException::class)
    fun authExceptionHandler(e: AuthenticationException): MaaResult<Unit> {
        return MaaStatusCode.AUTHENTICATION_REQUIRED.legacyFailure(e.message)
    }

    @ExceptionHandler(AccessDeniedException::class)
    fun accessDeniedHandler(): MaaResult<Unit> {
        return MaaStatusCode.ACCESS_DENIED.legacyFailure()
    }

    @ExceptionHandler(MultipartException::class)
    fun fileSizeThresholdHandler(e: MultipartException): MaaResult<Unit> {
        return fail(413, e.message)
    }

    @ExceptionHandler(ResponseStatusException::class)
    fun handleResponseStatusException(ex: ResponseStatusException): MaaResult<Unit> {
        return fail(ex.statusCode.value(), ex.message)
    }

    @ExceptionHandler(Exception::class)
    fun defaultExceptionHandler(e: Exception, request: HttpServletRequest): MaaResult<Unit> {
        log.error { "${request.method} ${request.requestURI}: ${e.safeTrace()}" }
        return fail(500, "服务器内部错误")
    }

    // 库异常的 message 可能含请求正文或 SQL 绑定值。
    private fun Throwable.safeTrace() = "${javaClass.name}\n${stackTrace.joinToString("\n")}"
}
