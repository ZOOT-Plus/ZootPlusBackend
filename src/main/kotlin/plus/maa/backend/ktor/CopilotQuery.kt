package plus.maa.backend.ktor

import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLQueryComponent
import io.ktor.server.request.ApplicationRequest
import io.ktor.server.request.queryString
import plus.maa.backend.controller.request.copilot.CopilotQueriesRequest
import plus.maa.backend.service.model.CopilotSetStatus
import plus.maa.backend.service.model.CopilotType

internal open class RequestError(message: String, val code: Int = 400) : Exception(message)
internal class QueryError(detail: String) : RequestError("参数校验错误: $detail")

internal fun ApplicationRequest.queryValues(): Map<String, List<String>> {
    // Ktor Parameters 会合并 LIMIT 和 limit，也会丢掉无等号的空值。
    return try {
        queryString().splitToSequence('&').groupBy(
            { it.substringBefore('=').decodeURLQueryComponent(plusIsSpace = true) },
            { it.substringAfter('=', "").decodeURLQueryComponent(plusIsSpace = true) },
        )
    } catch (_: URLDecodeException) {
        throw QueryError("查询参数编码错误")
    }
}

internal fun ApplicationRequest.copilotQuery(): CopilotQueriesRequest {
    val values = queryValues()
    fun param(name: String) = values[name]?.firstOrNull()
    val defaults = CopilotQueriesRequest()
    return CopilotQueriesRequest(
        page = values["page"]?.intValue() ?: defaults.page,
        limit = values["limit"]?.intValue() ?: defaults.limit,
        levelKeyword = param("levelKeyword") ?: param("level_keyword"),
        operator = param("operator"),
        content = param("content"),
        document = param("document"),
        uploaderId = param("uploaderId") ?: param("uploader_id"),
        desc = param("desc")?.booleanValue() ?: defaults.desc,
        orderBy = param("orderBy") ?: param("order_by"),
        language = param("language"),
        copilotIds = (values["copilotIds"] ?: values["copilot_ids"])?.ids(),
        status = param("status")?.enumValue<CopilotSetStatus>(),
        type = param("type")?.enumValue<CopilotType>(),
        onlyFollowing = param("onlyFollowing")?.booleanValue() ?: defaults.onlyFollowing,
    )
}

internal fun conversionFailure(type: String, reason: String, source: String = "java.lang.String"): Nothing =
    throw QueryError("Failed to convert value of type '$source' to required type '$type'; $reason")

internal fun String.number(): Long? {
    val value = filterNot(Char::isWhitespace)
    val unsigned = value.removePrefix("-")
    if (!unsigned.startsWith("0x", ignoreCase = true) && !unsigned.startsWith('#')) return value.toLongOrNull()
    return try {
        java.lang.Long.decode(value)
    } catch (_: NumberFormatException) {
        null
    }
}

internal fun List<String>.intValue(): Int {
    val value = first().number()
    if (value != null && value in Int.MIN_VALUE..Int.MAX_VALUE) return value.toInt()
    val type = if (size == 1) "java.lang.String" else "java.lang.String[]"
    conversionFailure("int", "For input string: \"${joinToString(",")}\"", type)
}

internal fun String.booleanValue() = asBoolean() ?: conversionFailure("boolean", "Invalid boolean value [$this]")

internal fun String.asBoolean(): Boolean? = when (trim().lowercase()) {
    "true", "on", "yes", "1" -> true
    "false", "off", "no", "0" -> false
    else -> null
}

internal inline fun <reified T : Enum<T>> String.enumValue(): T? {
    if (isBlank()) return null
    val name = T::class.java.name
    return enumValues<T>().find { it.name == trim() }
        ?: conversionFailure(name, "Failed to convert from type [java.lang.String] to type [$name] for value [$this]")
}

private fun List<String>.ids(): List<Long?> {
    if (singleOrNull() == "") return emptyList()
    val values = singleOrNull()?.split(',') ?: this
    return values.map {
        // 空槽在 SQL IN 中不匹配任何作业，不能把全空列表变成无筛选。
        if (it.isBlank()) return@map null
        val source = if (size == 1) "java.lang.String" else "java.lang.String[]"
        it.number() ?: throw QueryError(
            "Failed to convert property value of type '$source' to required type 'java.util.List' " +
                "for property 'copilotIds'; For input string: \"${singleOrNull() ?: it}\"",
        )
    }
}
