package plus.maa.backend.repository.entity.gamedata

import kotlinx.serialization.Serializable

@Serializable
data class ArkStage(
    /** 例如 Activities/ACT5D0/level_act5d0_ex08，匹配时需转为小写。 */
    val levelId: String?,
    /** 例如 act14d7_zone2。 */
    val zoneId: String,
    /** 例如 act5d0_ex08。 */
    val stageId: String,
    /** 例如 CB-EX8；部分活动关卡没有编号。 */
    val code: String?,
)
