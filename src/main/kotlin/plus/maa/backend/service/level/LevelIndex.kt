package plus.maa.backend.service.level

import plus.maa.backend.repository.entity.ArkLevelEntity

/** 作业里的关卡可能是 stage_id、level_id，也可能是唯一指向某一关的代号或名称。 */
internal fun buildLevelIndex(levels: List<ArkLevelEntity>): Map<String, ArkLevelEntity> {
    val catalog = levels.filter { !it.stageId.isNullOrBlank() }
    return buildMap {
        catalog.forEach { level -> putIfAbsent(level.stageId!!.trim().lowercase(), level) }
        catalog.forEach { level ->
            val key = level.levelId?.trim()?.lowercase()
            if (!key.isNullOrEmpty()) putIfAbsent(key, level)
        }
        catalog.flatMap { level ->
            listOfNotNull(level.catThree, level.name).filter { it.isNotBlank() }.map { it.trim().lowercase() to level }
        }.groupBy({ it.first }, { it.second }).forEach { (alias, matches) ->
            // Bare names and codes prefer the normal variant, but must identify a single stage.
            matches.sortedBy { it.stageId!!.length }.distinctBy {
                it.stageId!!.removeSuffix("#f#").replace("bossrush_tm", "bossrush_")
            }.singleOrNull()?.let { putIfAbsent(alias, it) }
        }
    }
}
