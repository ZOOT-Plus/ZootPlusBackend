package plus.maa.backend.controller.response.copilot

import io.swagger.v3.oas.annotations.media.Schema
import kotlinx.serialization.Serializable

@Schema(description = "仅在 withSize=true 时返回 width 和 height，否则省略这两个字段。")
@Serializable
data class ArkLevelInfoV2(
    val levelId: String,
    val stageId: String,
    val catOne: String,
    val catTwo: String,
    val catThree: String,
    val name: String,
    val width: Int? = null,
    val height: Int? = null,
)
