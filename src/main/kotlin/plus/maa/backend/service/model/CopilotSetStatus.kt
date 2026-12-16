package plus.maa.backend.service.model

import io.swagger.v3.oas.annotations.media.Schema
import kotlinx.serialization.Serializable

@Schema(description = "作业和作业集的可见性")
@Serializable
enum class CopilotSetStatus {
    /** 不在公开列表展示，仍可通过 ID 查看详情。 */
    PRIVATE,
    PUBLIC,
}
