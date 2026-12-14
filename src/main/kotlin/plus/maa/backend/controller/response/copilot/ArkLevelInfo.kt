package plus.maa.backend.controller.response.copilot

import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED
import kotlinx.serialization.Serializable

/**
 * @author john180
 */
@Serializable
data class ArkLevelInfo(
    val levelId: String,
    val stageId: String,
    val catOne: String,
    val catTwo: String,
    val catThree: String,
    val name: String,
    @field:Schema(requiredMode = REQUIRED)
    val width: Int = 0,
    @field:Schema(requiredMode = REQUIRED)
    val height: Int = 0,
)
