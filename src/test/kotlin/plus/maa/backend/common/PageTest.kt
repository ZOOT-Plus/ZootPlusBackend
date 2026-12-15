package plus.maa.backend.common

import org.junit.jupiter.api.Test
import plus.maa.backend.common.controller.PagedDTO
import plus.maa.backend.common.controller.toDto
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PageTest {
    @Test
    fun validatesRequestAndUsesLongOffset() {
        assertFailsWith<IllegalArgumentException> { PageRequest(-1, 1) }
        assertFailsWith<IllegalArgumentException> { PageRequest(0, 0) }
        assertFailsWith<IllegalArgumentException> { PageRequest(0, -1) }
        assertEquals(4_294_967_294L, PageRequest(Int.MAX_VALUE, 2).offset)
    }

    @Test
    fun currentPageAndTotalPagesAreIndependent() {
        val first = Page(listOf(1, 2), 4, PageRequest(0, 2))
        assertTrue(first.hasNext)
        assertEquals(2, first.totalPages)
        assertEquals(PagedDTO(true, 1, 4, listOf("1", "2")), first.mapItems(Int::toString).toDto())
        val last = Page(listOf(3, 4), 4, PageRequest(1, 2))
        assertFalse(last.hasNext)
        assertEquals(listOf(3, 4), last.toList())
    }

    @Test
    fun emptyPagesKeepTheCount() {
        val empty = Page(emptyList<Int>(), 0, PageRequest(0, 2))
        assertEquals(0, empty.totalPages)
        assertFalse(empty.hasNext)
        val beyond = Page(emptyList<Int>(), 3, PageRequest(2, 2))
        assertEquals(3L, beyond.total)
        assertEquals(2, beyond.totalPages)
        assertFalse(beyond.hasNext)
    }

    @Test
    fun nonEmptyLastPageReflectsInsertsAndDeletesAfterCount() {
        val request = PageRequest(1, 5)
        val inserted = Page(listOf(6, 7), 5, request)
        assertEquals(7L, inserted.total)
        assertEquals(2, inserted.totalPages)
        assertFalse(inserted.hasNext)
        assertEquals(6L, Page(listOf(6), 9, request).total)
        assertEquals(10L, Page(listOf(6), 10, request).total)
    }
}
