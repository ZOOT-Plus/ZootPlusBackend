package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class Mail(
    val host: String = "smtp.qq.com",
    val port: Int = 465,
    val from: String = "2842775752@qq.com",
    val user: String = "2842775752",
    val pass: String = "123456789",
    val starttls: Boolean = true,
    val ssl: Boolean = false,
)
