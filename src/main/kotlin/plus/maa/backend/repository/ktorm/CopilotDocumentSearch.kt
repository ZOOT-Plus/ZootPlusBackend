package plus.maa.backend.repository.ktorm

internal object CopilotDocumentSearch {
    const val CONFIG = "chinese_zh"

    /** 在字母数字段两侧补空格，避免 SCWS 将 H17 和 [H17-4] 中的 H17 切成不同词元。 */
    const val ASCII_RUN_PAD = "'([A-Za-z0-9]+)', ' \\1 ', 'g'"

    /** 必须与 V4 的 GIN 索引表达式一致，否则查询会退化为全表扫描。 */
    const val DOCUMENT_TSV =
        "to_tsvector('$CONFIG', regexp_replace(coalesce(title, '') || ' ' || coalesce(details, ''), $ASCII_RUN_PAD))"

    /** plainto 按 AND 匹配分词结果，不要求相邻，也不把引号、or 或连字符当成运算符。 */
    const val QUERY_CONDITION =
        "$DOCUMENT_TSV @@ plainto_tsquery('$CONFIG', regexp_replace(?, $ASCII_RUN_PAD))"

    const val AVAILABLE_SQL =
        "SELECT EXISTS (SELECT 1 FROM pg_ts_config WHERE cfgname = '$CONFIG' AND cfgnamespace = current_schema()::regnamespace)"

    /** 无分词配置时按字面子串匹配，% 和 _ 不作通配符。 */
    const val FALLBACK_CONDITION =
        "(coalesce(title, '') ILIKE ? ESCAPE '!' OR coalesce(details, '') ILIKE ? ESCAPE '!')"
}
