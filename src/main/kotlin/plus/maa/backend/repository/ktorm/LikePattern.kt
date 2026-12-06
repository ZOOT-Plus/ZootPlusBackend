package plus.maa.backend.repository.ktorm

/**
 * 构造配合 `LIKE/ILIKE ... ESCAPE '!'` 使用的子串匹配模式串（`%...%`）。
 *
 * 转义字符用 `!` 而不是默认的反斜杠：jdbi 的词法器把「反斜杠 + 引号」当作转义引号，
 * `ESCAPE '\'` 后一旦紧跟 `?` 占位符就会被吞掉（实测报 Superfluous positional param）。
 */
internal fun likeContainsPattern(keyword: String): String = "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
