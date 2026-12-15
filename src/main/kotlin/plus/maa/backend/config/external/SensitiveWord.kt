package plus.maa.backend.config.external

data class SensitiveWord(
    var path: String = "classpath:sensitive-word.txt",

    /** 每行一条正则表达式，检测前先移除匹配内容。 */
    var whitelistPath: String = "classpath:sensitive-word-whitelist.txt",
)
