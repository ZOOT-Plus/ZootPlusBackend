package plus.maa.backend.service.level.parser

import plus.maa.backend.repository.entity.ArkLevel
import plus.maa.backend.repository.entity.gamedata.ArkTilePos
import plus.maa.backend.service.level.ArkLevelType

interface ArkLevelParser {
    fun supportType(type: ArkLevelType): Boolean

    fun parseLevel(level: ArkLevel, tilePos: ArkTilePos): ArkLevel?
}
