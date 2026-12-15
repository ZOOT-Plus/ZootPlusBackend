package plus.maa.backend.repository.entity.gamedata

import kotlinx.serialization.Serializable

@Serializable
data class ArkZone(
    val zoneID: String,
    /** 例如“第一章”。 */
    val zoneNameFirst: String?,
    /** 例如“黑暗时代·下”。 */
    val zoneNameSecond: String?,
)
