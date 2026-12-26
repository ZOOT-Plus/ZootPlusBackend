package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class MailConfig(
    val notification: Boolean = true,
)
