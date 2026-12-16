package plus.maa.backend.controller

import io.mockk.mockk
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.config.external.MaaCopilotProperties
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class SystemControllerTest {
    @Test
    fun `root returns the original response after a one second async delay`() {
        val config = SerializationConfig()
        val mvc = MockMvcBuilders.standaloneSetup(SystemController(MaaCopilotProperties(), mockk(), mockk()))
            .setMessageConverters(config.kotlinSerializationHttpMessageConverter(config.kotlinJson()), JacksonJsonHttpMessageConverter())
            .build()

        val start = TimeSource.Monotonic.markNow()
        val result = mvc.perform(get("/")).andReturn()
        assertTrue(result.request.isAsyncStarted)
        val response = mvc.perform(asyncDispatch(result)).andExpect(status().isOk).andReturn().response
        assertTrue(start.elapsedNow() >= 1.seconds)
        assertEquals(
            Json.parseToJsonElement("""{"statusCode":200,"message":"Maa Copilot Server is Running","data":null}"""),
            Json.parseToJsonElement(response.contentAsString),
        )
    }
}
