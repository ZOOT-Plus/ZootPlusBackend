package plus.maa.backend.http

import jakarta.servlet.Filter
import kotlinx.coroutines.runBlocking
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader
import org.springframework.context.annotation.Import
import org.springframework.http.converter.HttpMessageConverters
import org.springframework.mock.web.MockFilterConfig
import org.springframework.mock.web.MockServletContext
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.support.GenericWebApplicationContext
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import plus.maa.backend.config.SerializationConfig
import plus.maa.backend.config.security.AuthenticationHelper
import plus.maa.backend.config.security.JwtAuthenticationTokenFilter
import plus.maa.backend.config.security.SecurityConfig
import plus.maa.backend.config.security.SecurityErrorHandler
import plus.maa.backend.controller.CopilotController
import plus.maa.backend.controller.SystemController
import plus.maa.backend.controller.UserController
import plus.maa.backend.filter.MaaEtagHeaderFilterRegistrationBean
import plus.maa.backend.handler.GlobalExceptionHandler

@EnableWebMvc
@EnableWebSecurity
@Import(
    SecurityConfig::class,
    SecurityErrorHandler::class,
    JwtAuthenticationTokenFilter::class,
    AuthenticationHelper::class,
    SerializationConfig::class,
    SystemController::class,
    CopilotController::class,
    plus.maa.backend.controller.ArkLevelController::class,
    plus.maa.backend.controller.WebhookController::class,
    plus.maa.backend.controller.CommentsAreaController::class,
    plus.maa.backend.controller.UserFollowController::class,
    plus.maa.backend.controller.MessageController::class,
    plus.maa.backend.controller.CopilotSetController::class,
    UserController::class,
    org.springframework.validation.beanvalidation.MethodValidationPostProcessor::class,
    GlobalExceptionHandler::class,
)
private class SpringRoutes(private val config: SerializationConfig) : WebMvcConfigurer {
    override fun configureMessageConverters(builder: HttpMessageConverters.ServerBuilder) {
        builder.withKotlinSerializationJsonConverter(config.kotlinSerializationHttpMessageConverter(config.kotlinJson()))
    }
}

class SpringRoutesTest : FirstRoutesContract() {
    override fun routes(test: suspend Http.() -> Unit) {
        GenericWebApplicationContext(MockServletContext()).use { context ->
            val beans = listOf(
                properties, jwt, git, build, service, users, email, sets, comments, messages, follows,
                levels, v2, recommendations, levelTask, backup,
            )
            for (bean in beans) {
                context.beanFactory.registerSingleton(bean.javaClass.name, bean)
            }
            AnnotatedBeanDefinitionReader(context).register(SpringRoutes::class.java)
            context.refresh()
            val etagFilter = checkNotNull(MaaEtagHeaderFilterRegistrationBean().filter)
            etagFilter.init(MockFilterConfig())
            val mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters<DefaultMockMvcBuilder>(context.getBean("springSecurityFilterChain", Filter::class.java))
                .addFilter<DefaultMockMvcBuilder>(etagFilter, "/copilot/query", "/arknights/level")
                .build()
            val client = Http { path, token, body, etag ->
                val req = if (body == null) get(path) else post(path).contentType("application/json").content(body)
                apiKey?.let { req.header("X-API-Key", it) }
                if (token != null) req.header("Authorization", "Bearer $token")
                if (etag != null) req.header("If-None-Match", etag)
                val res = mvc.perform(req).andReturn().response
                Response(res.status, res.getContentAsString(Charsets.UTF_8), res.getHeader("ETag"), res.getHeader("Cache-Control"))
            }
            runBlocking { client.test() }
        }
    }
}
