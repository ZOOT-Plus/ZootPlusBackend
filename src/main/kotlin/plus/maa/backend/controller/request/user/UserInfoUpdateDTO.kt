package plus.maa.backend.controller.request.user

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import kotlinx.serialization.Serializable

@Serializable
data class UserInfoUpdateDTO(
    @field:NotBlank(message = "用户名长度应在4-24位之间")
    @field:Size(min = 4, max = 24, message = "用户名长度应在4-24位之间")
    val userName: String,
)
