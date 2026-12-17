package plus.maa.backend.controller.request.copilot

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import plus.maa.backend.config.validation.JsonSchemaMatch
import plus.maa.backend.config.validation.JsonSchemaMatchValidator
import plus.maa.backend.service.model.CopilotSetStatus

@Schema(description = "type 指定作业类型：PRTS 为自动化脚本，VIDEO 为视频。省略或传 null 时按 PRTS 处理。")
@Serializable(with = CopilotCUDRequestSerializer::class)
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes(
    JsonSubTypes.Type(value = PrtsCUDRequest::class, name = "PRTS"),
    JsonSubTypes.Type(value = VideoCUDRequest::class, name = "VIDEO"),
)
sealed interface CopilotCUDRequest {
    val content: String
    val id: Long?

    @get:Schema(description = "省略时，上传默认公开，编辑保留当前可见性。")
    val status: CopilotSetStatus?
}

@Serializable
@SerialName("PRTS")
data class PrtsCUDRequest(
    @field:NotBlank(message = "作业内容必填")
    @JsonSchemaMatch(schema = JsonSchemaMatchValidator.COPILOT_SCHEMA_JSON)
    override val content: String = "",
    override val id: Long? = null,
    override val status: CopilotSetStatus? = null,
) : CopilotCUDRequest

@Serializable
@SerialName("VIDEO")
data class VideoCUDRequest(
    @field:NotBlank(message = "作业内容必填")
    @JsonSchemaMatch(schema = JsonSchemaMatchValidator.COPILOT_VIDEO_SCHEMA_JSON)
    override val content: String = "",
    override val id: Long? = null,
    override val status: CopilotSetStatus? = null,
) : CopilotCUDRequest

@Schema(description = "删除作业只需提供 id，无需指定 type。")
@Serializable
data class CopilotDeleteRequest(
    val id: Long? = null,
)
