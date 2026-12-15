package plus.maa.backend.repository.entity.gamedata

import kotlinx.serialization.Serializable

@Serializable
data class MaaArkStage(
    val code: String,
    val stageId: String?,
)
