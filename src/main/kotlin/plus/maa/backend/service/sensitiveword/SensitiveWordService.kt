package plus.maa.backend.service.sensitiveword

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.external.MaaCopilotProperties
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

class SensitiveWordService(
    maaCopilotProperties: MaaCopilotProperties,
    val json: Json,
) {
    private val matcher = with(maaCopilotProperties.sensitiveWord) {
        fun read(path: String): List<String> {
            if (path.startsWith("file:")) return Files.readAllLines(Path.of(URI(path).schemeSpecificPart))
            val name = path.removePrefix("classpath:").removePrefix("/")
            val stream = checkNotNull(SensitiveWordService::class.java.classLoader.getResourceAsStream(name)) { "找不到词表: $name" }
            return stream.bufferedReader().use { it.readLines() }
        }

        SensitiveWordMatcher(read(path), read(whitelistPath))
    }

    @PublishedApi
    internal fun internalValidate(value: String) {
        val detected = matcher.findAll(value)
        if (detected.isNotEmpty()) throw MaaResultException(MaaStatusCode.SENSITIVE_WORD, "包含敏感词：$detected")
    }

    final inline fun <reified T> validate(value: T) {
        if (value == null) return

        val text = if (value is String) value else json.encodeToString(value)

        return internalValidate(text)
    }
}
