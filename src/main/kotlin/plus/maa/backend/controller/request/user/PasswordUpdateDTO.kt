package plus.maa.backend.controller.request.user

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import kotlinx.serialization.Serializable

@Serializable
data class PasswordUpdateDTO(
    @field:NotBlank(message = "请输入原密码")
    val originalPassword: String,
    @field:NotBlank(message = "密码长度必须在8-32位之间")
    @field:Size(min = 8, max = 32, message = "密码长度必须在8-32位之间")
    val newPassword: String,
)
