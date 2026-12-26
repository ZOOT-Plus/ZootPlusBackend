package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class Vcode(
    /** 验证码有效期（秒）。 */
    val expire: Long = 600,
)
