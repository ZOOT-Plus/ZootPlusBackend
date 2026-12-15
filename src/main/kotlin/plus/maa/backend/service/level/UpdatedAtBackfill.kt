package plus.maa.backend.service.level

enum class UpdatedAtBackfillSource {
    STARTUP,
    DAILY,
}

data class UpdatedAtBackfillStat(
    val scanned: Int = 0,
    val inWindow: Int = 0,
    val outOfWindow: Int = 0,
    val written: Int = 0,
)
