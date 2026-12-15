package plus.maa.backend.repository.ktorm

/** 配合 LIKE 或 ILIKE 的 ESCAPE '!' 使用。反斜杠会让 Jdbi 误判引号并吞掉后续占位符。 */
internal fun likeContainsPattern(keyword: String): String = "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
