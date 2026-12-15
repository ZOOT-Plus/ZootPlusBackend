package plus.maa.backend.controller.request.user

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import kotlinx.serialization.Serializable

/** 密码重置验证码只发往已注册的邮箱。 */
@Serializable
data class PasswordResetVCodeDTO(
    /** 已注册的邮箱 */
    @field:NotBlank(message = "邮箱格式错误")
    @field:Email(message = "邮箱格式错误")
    val email: String,
)
