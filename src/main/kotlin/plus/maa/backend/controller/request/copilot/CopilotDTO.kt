package plus.maa.backend.controller.request.copilot

import kotlinx.serialization.Serializable
import plus.maa.backend.repository.entity.Copilot

/** 按外层请求类型解析，不依赖内容 JSON 中的类型字段。 */
@Serializable
sealed interface CopilotContentDTO {
    /** 匹配到关卡时替换为 stageId，否则保留原值。 */
    var stageName: String
    val doc: Copilot.Doc?
    val opers: List<Copilot.Operators>?
    val groups: List<Copilot.Groups>?
}

@Serializable
data class PrtsDTO(
    override var stageName: String = "",
    val difficulty: Int = 0,
    // 最低 MAA 版本。
    val minimumRequired: String,
    override val opers: List<Copilot.Operators>? = null,
    override val groups: List<Copilot.Groups>? = null,
    val actions: List<Copilot.Action>? = null,
    override val doc: Copilot.Doc? = null,
    val notification: Boolean = false,
) : CopilotContentDTO

@Serializable
data class VideoDTO(
    override var stageName: String = "",
    override val opers: List<Copilot.Operators>? = null,
    override val groups: List<Copilot.Groups>? = null,
    override val doc: Copilot.Doc? = null,
    val videoUrl: String,
    val notification: Boolean = false,
) : CopilotContentDTO
