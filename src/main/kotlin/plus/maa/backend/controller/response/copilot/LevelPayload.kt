package plus.maa.backend.controller.response.copilot

import io.swagger.v3.oas.annotations.media.Schema
import kotlinx.serialization.Serializable

@Schema(description = "当前关卡快照及版本号。下次请求可将 version 作为 v 参数。")
@Serializable
data class LevelPayload(
    val version: String,
    val levels: List<ArkLevelInfoV2>,
)
