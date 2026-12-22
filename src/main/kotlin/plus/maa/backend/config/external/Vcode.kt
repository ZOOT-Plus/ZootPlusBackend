package plus.maa.backend.config.external

data class Vcode(
    /** 验证码有效期（秒）。 */
    var expire: Long = 600,
)
