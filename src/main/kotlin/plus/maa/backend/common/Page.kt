package plus.maa.backend.common

data class PageRequest(val index: Int, val size: Int) {
    init {
        require(index >= 0) { "Page index must not be less than zero" }
        require(size > 0) { "Page size must not be less than one" }
    }

    val offset: Long = index.toLong() * size

    // 越界空页无法推算总数，仍需 COUNT。
    fun totalFor(rows: Int, count: () -> Long): Long = if (rows < size && (index == 0 || rows > 0)) offset + rows else count()
}

class Page<T>(val items: List<T>, total: Long, val request: PageRequest) : Iterable<T> by items {
    constructor(items: List<T>, request: PageRequest, count: () -> Long) :
        this(items, request.totalFor(items.size, count), request)

    // COUNT 和取数之间可能发生增删。非空末页按实际行数修正，空页保留 COUNT。
    val total: Long = if (items.isNotEmpty() && request.offset + request.size > total) request.offset + items.size else total
    val totalPages: Int = Math.ceilDiv(this.total, request.size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val hasNext: Boolean = request.offset + request.size < this.total

    fun <R> mapItems(transform: (T) -> R): Page<R> = Page(items.map(transform), total, request)
}
