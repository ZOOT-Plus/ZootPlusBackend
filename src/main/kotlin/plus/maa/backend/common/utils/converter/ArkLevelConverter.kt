package plus.maa.backend.common.utils.converter

import plus.maa.backend.controller.response.copilot.ArkLevelInfo
import plus.maa.backend.repository.entity.ArkLevelEntity

fun ArkLevelEntity.toArkLevelInfo() = ArkLevelInfo(
    levelId = levelId.orEmpty(),
    stageId = stageId.orEmpty(),
    catOne = catOne.orEmpty(),
    catTwo = catTwo.orEmpty(),
    catThree = catThree.orEmpty(),
    name = name.orEmpty(),
    width = width,
    height = height,
)
