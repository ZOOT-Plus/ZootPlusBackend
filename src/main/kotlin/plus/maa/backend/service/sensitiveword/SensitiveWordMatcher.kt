package plus.maa.backend.service.sensitiveword

internal class SensitiveWordMatcher(words: List<String>, whitelist: List<String>) {
    private class Node {
        val children = HashMap<Char, Node>()
        var terminal = false
        var wholeToken = false
    }

    private val root = Node()
    private val exemptions = whitelist.filterNot(String::isBlank).takeIf { it.isNotEmpty() }
        ?.joinToString("|") { "($it)" }?.toRegex()

    init {
        for (word in words) {
            val key = word.filterNot(::isStopChar)
            if (key.isEmpty()) continue
            var node = root
            for (ch in key) node = node.children.getOrPut(ch) { Node() }
            node.terminal = true
            node.wholeToken = key.all(::isAsciiAlphanumeric)
        }
    }

    fun findAll(text: String): List<String> = buildList {
        for (part in exemptions?.splitToSequence(text) ?: sequenceOf(text)) {
            var start = 0
            while (start < part.length) {
                val end = matchEnd(part, start)
                if (end == null) {
                    start++
                } else {
                    add(part.substring(start, end))
                    start = end
                }
            }
        }
    }

    private fun matchEnd(text: String, start: Int): Int? {
        var node = root
        for (i in start until text.length) {
            val ch = text[i]
            if (i > start && isStopChar(ch)) continue
            node = node.children[ch] ?: return null
            if (!node.terminal) continue
            if (!node.wholeToken || isWholeToken(text, start, i)) return i + 1
        }
        return null
    }

    private fun isWholeToken(text: String, start: Int, last: Int) =
        !isAsciiAlphanumeric(text.getOrNull(start - 1)) && !isAsciiAlphanumeric(text.getOrNull(last + 1))
}

private fun isAsciiAlphanumeric(ch: Char?): Boolean = ch != null && (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9')

// 沿用原词表的停用字符。半角 / 和括号是边界，逗号和括号还用于匹配字面量 ,()。
private val stopChars = (
    "!\"#$%&'*+-.:;<=>?@\\]^_`{|}~" +
        "、。·ˉˇ々—～‖…‘’“”〔〕〈〉《》「」『』〖〗【】±＋－×÷∧∨∑∏∪∩∈√⊥⊙∫∮≡≌≈∽∝≠≮≯≤≥∞∶∵∴∷♂♀°′〃℃＄¤￠￡‰§" +
        "☆★〇○●◎◇◆□■△▽⊿▲▼◣◤◢◥▁▂▃▄▅▆▇█▉▊▋▌▍▎▏▓※→←↑↓↖↗↘↙〓ⅰⅱⅲⅳⅴⅵⅶⅷⅸⅹ①②③④⑤⑥⑦⑧⑨⑩" +
        "⒈⒉⒊⒋⒌⒍⒎⒏⒐⒑⒒⒓⒔⒕⒖⒗⒘⒙⒚⒛⑴⑵⑶⑷⑸⑹⑺⑻⑼⑽⑾⑿⒀⒁⒂⒃⒄⒅⒆⒇ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩⅪⅫ" +
        "！＃￥％＆（）＊，．／０１２３４５６７８９：；＜＝＞？＠＼＾＿｛｜｝ΡΥΦΧΨΩαβγδεζηθικλμνξοπρστυφχψω﹊﹍╭╮╰╯\uE83A卐㎎㎏㎜㎝㎞㎡㏄㏎㏑㏒㏕"
    ).toSet()

private fun isStopChar(ch: Char): Boolean = Character.isWhitespace(ch) || ch in stopChars
