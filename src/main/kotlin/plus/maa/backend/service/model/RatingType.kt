package plus.maa.backend.service.model

enum class RatingType(val display: Int) {
    LIKE(1),
    DISLIKE(2),
    NONE(0),
    ;

    fun countLike() = if (this == LIKE) 1L else 0L

    fun countDislike() = if (this == DISLIKE) 1L else 0L

    companion object {
        fun fromRatingType(type: String?): RatingType = when (type) {
            "Like" -> LIKE
            "Dislike" -> DISLIKE
            else -> NONE
        }
    }
}
