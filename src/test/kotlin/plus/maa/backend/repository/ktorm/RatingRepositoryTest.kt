package plus.maa.backend.repository.ktorm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import plus.maa.backend.repository.TestDbSupport
import plus.maa.backend.repository.entity.Rating
import plus.maa.backend.repository.entity.RatingEntity
import plus.maa.backend.service.model.RatingCount
import plus.maa.backend.service.model.RatingType
import java.time.LocalDateTime

class RatingRepositoryTest : TestDbSupport() {
    private val repository = RatingRepository(jdbi)

    private val time = LocalDateTime.of(2025, 1, 1, 12, 0)
    private val vote = RatingEntity(type = Rating.KeyType.COPILOT, key = "a", userId = "u1", rating = RatingType.LIKE, rateTime = time)

    @Test
    fun insertOrGetReturnsTheOriginalVoteOnConflict() {
        val first = repository.insertOrGet(vote)
        assertTrue(first.id > 0)
        assertEquals(vote.copy(id = first.id), first)
        assertEquals(first, repository.insertOrGet(vote.copy(rating = RatingType.NONE, rateTime = time.plusDays(1))))
        assertNull(repository.findByTypeAndKeyAndUserId(vote.type, "b", "u1"))
        assertNull(repository.findByTypeAndKeyAndUserId(vote.type, "a", "u2"))
        assertNull(repository.findByTypeAndKeyAndUserId(Rating.KeyType.COMMENT, "a", "u1"))
        assertEquals(1L, repository.count())
    }

    @Test
    fun snapshotUpdatePreservesConcurrentChangesButDetachedUpdateReplacesThem() {
        val inserted = repository.insertEntity(vote)
        val loaded = repository.findById(inserted.id)!!
        val later = time.plusDays(1)
        inserted.rateTime = later
        repository.updateEntity(inserted)

        loaded.rating = RatingType.NONE
        repository.updateEntity(loaded)
        assertEquals(loaded.copy(rateTime = later), repository.findById(loaded.id))

        repository.updateEntity(loaded.copy())
        assertEquals(loaded, repository.findById(loaded.id))
    }

    @Test
    fun savePreservesExplicitIdsWithoutAdvancingTheSequence() {
        val explicit = repository.save(vote.copy(id = 42))
        assertEquals(42L, explicit.id)
        assertEquals(1L, repository.save(vote.copy(userId = "u2")).id)
        explicit.rating = RatingType.DISLIKE
        repository.save(explicit)
        assertEquals(explicit, repository.findById(42L))
    }

    @Test
    fun totalsGroupAllVotesByKeyButAfterExcludesTheBoundary() {
        repository.insertEntity(vote.copy(rateTime = time.minusDays(1)))
        repository.insertEntity(vote.copy(userId = "u2"))
        repository.insertEntity(vote.copy(userId = "u3", rating = RatingType.DISLIKE, rateTime = time.plusDays(1)))
        repository.insertEntity(vote.copy(type = Rating.KeyType.COMMENT, key = "b", rateTime = time.plusDays(1)))

        assertEquals(mapOf("a" to 3L, "b" to 1L), repository.getAllRatingCount().asCountMap())
        assertEquals(mapOf("a" to 1L, "b" to 1L), repository.getRatingCountAfter(time).asCountMap())
        assertTrue(repository.getRatingCountAfter(time.plusDays(1)).isEmpty())
    }

    @Test
    fun filteredCountsIncludeTheBoundaryAndRespectTypeKeysAndRating() {
        repository.insertEntity(vote.copy())
        repository.insertEntity(vote.copy(userId = "u2", rateTime = time.plusDays(1)))
        repository.insertEntity(vote.copy(userId = "u3", rateTime = time.minusDays(1)))
        repository.insertEntity(vote.copy(key = "b"))
        repository.insertEntity(vote.copy(key = "c"))
        repository.insertEntity(vote.copy(type = Rating.KeyType.COMMENT))
        repository.insertEntity(vote.copy(userId = "u4", rating = RatingType.DISLIKE))

        fun counts(keys: List<String>) = repository.countByTypeKeyInRatingAfter(vote.type, keys, RatingType.LIKE, time)
        assertEquals(mapOf("a" to 2L, "b" to 1L), counts(listOf("a", "b")).asCountMap())
        assertTrue(counts(emptyList()).isEmpty())
    }

    @Test
    fun latestFeedbackIncludesOnlyPositiveCopilotRatingsForRequestedKeys() {
        repository.insertEntity(vote.copy())
        repository.insertEntity(vote.copy(userId = "u2", rateTime = time.minusDays(1)))
        repository.insertEntity(vote.copy(userId = "u3", rating = RatingType.DISLIKE, rateTime = time.plusDays(1)))
        repository.insertEntity(vote.copy(type = Rating.KeyType.COMMENT, rateTime = time.plusDays(2)))
        repository.insertEntity(vote.copy(key = "b"))

        assertEquals(mapOf("a" to time), repository.latestPositiveCopilotTimes(listOf("a", "missing")))
        assertTrue(repository.latestPositiveCopilotTimes(emptyList()).isEmpty())
    }

    private fun List<RatingCount>.asCountMap() = associate { it.key to it.count }
}
