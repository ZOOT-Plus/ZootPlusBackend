package plus.maa.backend.service.level

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import plus.maa.backend.config.external.MaaCopilotProperties
import plus.maa.backend.repository.GithubRepository
import plus.maa.backend.service.recommendation.RecommendationOperator
import plus.maa.backend.service.recommendation.recommendationOperators
import java.time.Duration
import kotlin.test.assertFailsWith

internal fun GithubRepository.stubGameFiles() = mutableMapOf(
    "stage_table.json" to """{"stages":{}}""",
    "zone_table.json" to """{"zones":{}}""",
    "activity_table.json" to """{"zoneToActivity":{},"basicInfo":{}}""",
    "climb_tower_table.json" to """{"towers":{}}""",
    "crisis_v2_table.json" to """{"seasonInfoDataMap":{}}""",
    "character_table.json" to "{}",
    "uniequip_table.json" to """{"equipDict":{}}""",
).also { files ->
    coEvery { getRaw(any(), any()) } answers {
        files.getValue(firstArg<String>().substringAfterLast('/')).encodeToByteArray()
    }
}

class ArkGameDataHolderTest {
    private val github = mockk<GithubRepository>()
    private val service = ArkLevelService(MaaCopilotProperties(), github, mockk(), mockk(), mockk(), Dispatchers.IO) { }

    private val files = github.stubGameFiles()

    private fun expireSnapshot() {
        service.javaClass.getDeclaredField("dataHolderLoadedAt").apply {
            isAccessible = true
            setLong(service, System.nanoTime() - Duration.ofDays(2).toNanos())
        }
    }

    @Test
    fun `resource tables provide operator identities stars and ordered module types`() = runTest {
        files["character_table.json"] = """{
                "char_103_angel":{"name":"能天使","profession":"SNIPER","rarity":5},
                "char_285_medic2":{"name":"Lancet-2","profession":"MEDIC","rarity":0},
                "char_002_amiya":{"name":"阿米娅","profession":"CASTER","rarity":4},
                "char_1001_amiya2":{"name":"阿米娅","profession":"WARRIOR","rarity":4},
                "char_512_aprot":{"name":"暮落","profession":"SPECIAL","rarity":4},
                "char_000_npc":{"name":"召唤物","profession":"SNIPER","rarity":0,"subProfessionId":"notchar1"},
                "trap_000_trap":{"name":"陷阱","profession":"TRAP","rarity":0}
            }"""
        files["uniequip_table.json"] = """{"equipDict":{
                "x":{"charId":"char_103_angel","typeName1":"MAR","typeName2":"X","charEquipOrder":3},
                "original":{"charId":"char_103_angel","typeName1":"ORIGINAL","typeName2":null,"charEquipOrder":0},
                "unknown":{"charId":"char_103_angel","typeName1":"MAR","typeName2":"Z","charEquipOrder":2},
                "y":{"charId":"char_103_angel","typeName1":"MAR","typeName2":"Y","charEquipOrder":1},
                "duplicate":{"charId":"char_103_angel","typeName1":"MAR","typeName2":"X","charEquipOrder":4}
            }}"""
        val data = service.gameData()
        assertEquals("能天使", data.findCharacter("mem_angel")?.name)
        assertEquals(
            listOf(
                RecommendationOperator("char_103_angel", "能天使", "Sniper", 6, listOf(0, 2, null, 1)),
                RecommendationOperator("char_285_medic2", "Lancet-2", "Medic", 1),
                RecommendationOperator("char_002_amiya", "阿米娅", "Caster", 5),
                RecommendationOperator("char_1001_amiya2", "阿米娅", "Warrior", 5),
            ),
            recommendationOperators(data),
        )
    }

    @Test
    fun `game resources share concurrent loads and refresh after one day`() = runTest {
        val (first, concurrent) = List(2) { async { service.gameData() } }.awaitAll()
        assertSame(first, concurrent)
        assertSame(first, service.gameData())
        coVerify(exactly = 1) { github.getRaw(match { it.endsWith("stage_table.json") }, any()) }

        expireSnapshot()
        val refreshed = service.gameData()
        assertNotSame(first, refreshed)
        assertSame(refreshed, service.gameData())
    }

    @Test
    fun `failed resource refresh keeps the previous snapshot and cancellation propagates`() = runTest {
        val stages = files.remove("stage_table.json")!!
        assertFailsWith<IllegalStateException> { service.gameData() }
        files["stage_table.json"] = stages
        val previous = service.gameData()
        expireSnapshot()
        files.remove("stage_table.json")
        assertSame(previous, service.gameData())
        coEvery { github.getRaw(match { it.endsWith("stage_table.json") }, any()) } throws CancellationException("cancelled")
        assertFailsWith<CancellationException> { service.gameData() }
    }
}
