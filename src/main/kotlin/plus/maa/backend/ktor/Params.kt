package plus.maa.backend.ktor

import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.RoutingCall
import plus.maa.backend.service.model.CommentStatus

internal val ApplicationCall.params get() = Params(request.queryValues())
internal fun RoutingCall.pathId(name: String = "id") = Params(mapOf(name to listOf(checkNotNull(pathParameters[name])))).long(name)

internal class Params(private val values: Map<String, List<String>>) {
    private fun missing(name: String): Nothing = throw RequestError("请求参数缺失:$name")

    private fun invalid(name: String, type: String, value: String, detail: String = "For input string: \"$value\""): Nothing {
        val source = if ((values[name]?.size ?: 0) > 1) "java.lang.String[]" else "java.lang.String"
        throw RequestError("参数类型不匹配:Method parameter '$name': Failed to convert value of type '$source' to required type '$type'; $detail")
    }

    fun required(name: String) = values[name]?.joinToString(",") ?: missing(name)

    fun int(name: String, default: Int): Int {
        val text = values[name]?.first() ?: return default
        val number = text.number()
        if (number == null || number !in Int.MIN_VALUE..Int.MAX_VALUE) invalid(name, "int", text)
        return number.toInt()
    }

    fun long(name: String): Long {
        val raw = values[name]?.first() ?: missing(name)
        return raw.number() ?: invalid(name, "long", raw)
    }

    fun boolean(name: String, default: Boolean? = null, emptyAsDefault: Boolean = false): Boolean {
        val raw = values[name]?.first() ?: return default ?: missing(name)
        if (raw.isEmpty() && emptyAsDefault && default != null) return default
        return raw.asBoolean() ?: invalid(name, "boolean", raw, "Invalid boolean value [$raw]")
    }

    fun commentStatus(): CommentStatus {
        val raw = values["status"]?.first()?.takeUnless { it.isEmpty() } ?: missing("status")
        val name = CommentStatus::class.java.name
        return CommentStatus.entries.find { it.name == raw.trim() } ?: invalid(
            "status",
            name,
            raw,
            "Failed to convert from type [java.lang.String] to type [@org.springframework.web.bind.annotation.RequestParam $name] for value [$raw]",
        )
    }

    fun ids(): List<Long> {
        val raw = values["ids"] ?: missing("ids")
        if (raw.singleOrNull() == "") return emptyList()
        val ids = raw.singleOrNull()?.split(',') ?: raw
        return ids.map {
            // 旧绑定器将空成员转为 null，批量查询返回业务码 500。
            if (it.isBlank()) throw RequestError("服务器内部错误", 500)
            it.number() ?: invalid("ids", "java.util.List", raw.singleOrNull() ?: it)
        }
    }
}
