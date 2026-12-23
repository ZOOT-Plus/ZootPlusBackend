package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class Vcode(
    /** 验证码有效期（秒）。 */
    var expire: Long = 600,
)
