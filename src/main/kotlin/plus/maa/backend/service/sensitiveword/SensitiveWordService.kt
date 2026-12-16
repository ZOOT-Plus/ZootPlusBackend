package plus.maa.backend.service.sensitiveword

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.springframework.core.io.ResourceLoader
import org.springframework.stereotype.Service
import plus.maa.backend.common.MaaResultException
import plus.maa.backend.common.MaaStatusCode
import plus.maa.backend.config.external.MaaCopilotProperties

@Service
class SensitiveWordService(
    resources: ResourceLoader,
    maaCopilotProperties: MaaCopilotProperties,
    val json: Json,
) {
    private val matcher = with(maaCopilotProperties.sensitiveWord) {
        fun read(path: String) = resources.getResource(path).inputStream.bufferedReader().use { it.readLines() }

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
