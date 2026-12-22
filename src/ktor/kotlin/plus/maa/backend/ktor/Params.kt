package plus.maa.backend.ktor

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

    fun ids(): List<Long> {
        val raw = values["ids"] ?: missing("ids")
        if (raw.singleOrNull() == "") return emptyList()
        val ids = raw.singleOrNull()?.split(',') ?: raw
        return ids.map { it.number() ?: invalid("ids", "java.util.List", raw.singleOrNull() ?: it) }
    }
}
