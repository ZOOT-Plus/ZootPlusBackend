package plus.maa.backend.controller.request.user

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import kotlinx.serialization.Serializable

@Schema(description = "使用邮箱验证码重置密码，无需原密码。")
@Serializable
data class PasswordResetDTO(
    @field:Schema(description = "已注册的邮箱")
    @field:NotBlank(message = "邮箱格式错误")
    @field:Email(message = "邮箱格式错误")
    val email: String,
    @field:Schema(description = "邮件中的验证码")
    @field:NotBlank(message = "请输入验证码")
    val activeCode: String,
    @field:Schema(description = "新密码")
    @field:NotBlank(message = "请输入用户密码")
    val password: String,
)
