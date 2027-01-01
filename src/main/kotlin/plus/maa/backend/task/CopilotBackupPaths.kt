package plus.maa.backend.task

import plus.maa.backend.repository.entity.ArkLevelEntity
import plus.maa.backend.service.level.buildLevelIndex

/** 每轮构建一次关卡索引。用户提交的 stage_name 只用来查询，绝不直接作为路径。 */
internal class CopilotBackupPaths(levels: List<ArkLevelEntity>) {
    private val catalog = levels.sortedWith(compareBy({ it.stageId.orEmpty().endsWith("#f#") }, { it.id }))
    private val index = buildLevelIndex(catalog)
    private val resolved = mutableMapOf<String, String?>()

    fun directory(stageName: String): String? {
        val key = stageName.trim().lowercase()
        if (key.isEmpty()) return null
        if (key !in resolved) {
            val level = index[key] ?: index[key.removeSuffix("#f#")]
            resolved[key] = if (level != null) {
                directoryOf(level)
            } else {
                // 兼容旧作业的 level_id 片段。按字面匹配，多个不同目录时不猜测。
                catalog.asSequence()
                    .filter { it.levelId?.contains(key, ignoreCase = true) == true }
                    .map(::directoryOf)
                    .distinct()
                    .singleOrNull()
            }
        }
        return resolved[key]
    }

    private fun directoryOf(level: ArkLevelEntity): String? {
        val parts = listOfNotNull(level.catOne, level.catTwo, level.catThree).filterNot { it.isBlank() }
        if (parts.isEmpty() || parts.any(::unsafeSegment)) return null
        return parts.joinToString("/")
    }

    private fun unsafeSegment(part: String): Boolean = part == "." || part == ".." || part.equals(".git", ignoreCase = true) ||
        '/' in part || '\\' in part || part.any(Char::isISOControl)
}
