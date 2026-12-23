package plus.maa.backend.config.external

import kotlinx.serialization.Serializable

@Serializable
data class SensitiveWord(
    var path: String = "classpath:sensitive-word.txt",

    /** 每行一条正则表达式，命中区间不检测，两侧文本分开匹配。 */
    var whitelistPath: String = "classpath:sensitive-word-whitelist.txt",
)
