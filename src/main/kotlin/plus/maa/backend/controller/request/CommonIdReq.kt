package plus.maa.backend.controller.request

import jakarta.validation.constraints.NotNull
import kotlinx.serialization.Serializable

@Serializable
data class CommonIdReq<T>(
    @field:NotNull(message = "id必填")
    val id: T,
)
