package plus.maa.backend.controller

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.http.converter.json.KotlinSerializationJsonHttpMessageConverter
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.config.security.AuthenticationHelper
import plus.maa.backend.service.CopilotService
import plus.maa.backend.service.recommendation.OperatorRecommendationService
import plus.maa.backend.service.recommendation.RecommendationQuery
import plus.maa.backend.service.recommendation.RecommendationResult
import plus.maa.backend.service.recommendation.RecommendationScope
import kotlin.test.assertEquals

class OperatorRecommendationControllerTest {
    private val recommendations = mockk<OperatorRecommendationService>()
    private lateinit var mvc: MockMvc

    @BeforeEach
    fun setup() {
        val controller =
            CopilotController(mockk<CopilotService>(), mockk<AuthenticationHelper>(), MockHttpServletResponse(), recommendations)
        val validator = LocalValidatorFactoryBean().apply { afterPropertiesSet() }
        mvc = MockMvcBuilders.standaloneSetup(controller)
            .setValidator(validator)
            .setMessageConverters(KotlinSerializationJsonHttpMessageConverter(SerializationConfig().kotlinJson()))
            .build()
        every { recommendations.recommend(any()) } returns RecommendationResult(
            generatedAt = "2026-07-10T12:00:00",
            operationCount = 0,
            familyCount = 0,
            invalidCount = 0,
            categories = emptyList(),
            activities = emptyList(),
            stages = emptyList(),
            recommendations = emptyList(),
        )
    }

    @Test
    fun `query constructor defaults bind and response is serializable`() {
        val response = mvc.perform(get("/copilot/recommendations")).andExpect(status().isOk).andReturn().response
        val data = Json.parseToJsonElement(response.contentAsString).jsonObject.getValue("data").jsonObject
        assertEquals(JsonPrimitive(3), data["algorithm_version"])
        verify { recommendations.recommend(RecommendationQuery()) }
        mvc.perform(get("/copilot/recommendations").param("scope", "HISTORY").param("days", "0").param("coverage", "0.9"))
            .andExpect(status().isOk)
        verify { recommendations.recommend(RecommendationQuery(scope = RecommendationScope.HISTORY, days = 0, coverage = 0.9)) }
    }

    @Test
    fun `valid presets and legacy default windows bind to the requested query`() {
        for ((days, coverage, count) in listOf(Triple(0, 0.8, 5), Triple(90, 0.6, 1), Triple(180, 0.8, 5), Triple(365, 0.9, 10))) {
            mvc.perform(
                get("/copilot/recommendations")
                    .param("days", days.toString())
                    .param("coverage", coverage.toString())
                    .param("minOperationCount", count.toString()),
            ).andExpect(status().isOk)
            verify { recommendations.recommend(RecommendationQuery(days = days, coverage = coverage, minOperationCount = count)) }
        }
    }

    @Test
    fun `unsupported presets are rejected before calculation`() {
        listOf("0", "-1", "2", "6", "11", "1.5", "bad", "2147483648").forEach { count ->
            mvc.perform(get("/copilot/recommendations").param("minOperationCount", count)).andExpect(status().isBadRequest)
        }
        listOf("0.1", "0.7", "0.81", "NaN", "Infinity").forEach {
            mvc.perform(get("/copilot/recommendations").param("coverage", it)).andExpect(status().isBadRequest)
        }
        listOf("-1", "1", "91", "366", "3650").forEach {
            mvc.perform(get("/copilot/recommendations").param("days", it)).andExpect(status().isBadRequest)
        }
        mvc.perform(get("/copilot/recommendations").param("scope", "bad")).andExpect(status().isBadRequest)
        mvc.perform(get("/copilot/recommendations").param("stageId", "s".repeat(201))).andExpect(status().isBadRequest)
        verify(exactly = 0) { recommendations.recommend(any()) }
    }
}
