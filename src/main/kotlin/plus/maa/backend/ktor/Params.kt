package plus.maa.backend.ktor

import io.ktor.http.Parameters
import io.ktor.server.plugins.MissingRequestParameterException
import io.ktor.server.plugins.ParameterConversionException
import io.ktor.server.routing.RoutingCall
import io.ktor.server.util.getOrFail

internal class RequestError(message: String, val code: Int = 400) : Exception(message)

internal fun RoutingCall.pathId(name: String = "id") = pathParameters.getOrFail<Long>(name)

// Ktor 的 Boolean 转换会把拼错的值也当成 false。
internal fun Parameters.boolean(name: String, default: Boolean? = null): Boolean = when (this[name]) {
    null -> default ?: throw MissingRequestParameterException(name)
    "true", "1" -> true
    "false", "0" -> false
    else -> throw ParameterConversionException(name, "Boolean")
}

internal fun Parameters.ids(name: String): List<Long>? {
    val values = getAll(name) ?: return null
    val ids = values.singleOrNull()?.split(',') ?: values
    if (ids.isEmpty()) throw MissingRequestParameterException(name)
    return ids.map { it.toLongOrNull() ?: throw ParameterConversionException(name, "Long") }
}
