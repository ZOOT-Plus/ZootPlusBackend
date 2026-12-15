package plus.maa.backend.service.level

enum class LevelNameRepairSource {
    STARTUP,
    SYNC,
    DAILY,
}

data class LevelNameRepairStat(
    val scanned: Int,
    val repaired: Int,
    /** 查询后已被其他任务填好的行，不计入失败。 */
    val skipped: Int,
    /** 尚未解析出活动名，留待下次重试。 */
    val stillEmpty: Int,
)
