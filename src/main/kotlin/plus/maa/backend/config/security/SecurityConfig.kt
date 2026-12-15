package plus.maa.backend.config.security

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.config.Customizer
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer
import org.springframework.security.config.annotation.web.configurers.ExceptionHandlingConfigurer
import org.springframework.security.config.annotation.web.configurers.SessionManagementConfigurer
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter

@Configuration
class SecurityConfig(
    private val authenticationConfiguration: AuthenticationConfiguration,
    private val jwtAuthenticationTokenFilter: JwtAuthenticationTokenFilter,
    private val authenticationEntryPoint: AuthenticationEntryPointImpl,
    private val accessDeniedHandler: AccessDeniedHandlerImpl,
) {
    @Bean
    fun passwordEncoder() = BCryptPasswordEncoder()

    @Bean
    @Throws(Exception::class)
    fun authenticationManager(): AuthenticationManager = authenticationConfiguration.authenticationManager

    @Bean
    @Throws(Exception::class)
    fun filterChain(http: HttpSecurity): SecurityFilterChain {
        http
            .csrf { obj: CsrfConfigurer<HttpSecurity> -> obj.disable() }
            .sessionManagement { sessionManagement: SessionManagementConfigurer<HttpSecurity?> ->
                sessionManagement.sessionCreationPolicy(
                    SessionCreationPolicy.STATELESS,
                )
            }

        http.authorizeHttpRequests { authorize ->
            authorize
                .requestMatchers(*URL_WHITELIST)
                .anonymous()
                .requestMatchers(*URL_PERMIT_ALL)
                .permitAll()
                .requestMatchers(*URL_AUTHENTICATION_1)
                .hasAuthority("1")
                .requestMatchers(*URL_AUTHENTICATION_2)
                .hasAuthority("2")
                .anyRequest()
                .authenticated()
        }
        http.addFilterBefore(jwtAuthenticationTokenFilter, UsernamePasswordAuthenticationFilter::class.java)

        http.exceptionHandling { exceptionHandling: ExceptionHandlingConfigurer<HttpSecurity?> ->
            exceptionHandling
                .authenticationEntryPoint(
                    authenticationEntryPoint,
                ).accessDeniedHandler(accessDeniedHandler)
        }

        http.cors(Customizer.withDefaults())
        return http.build()
    }

    companion object {
        private val URL_WHITELIST =
            arrayOf(
                "/user/login",
                "/user/register",
                "/user/sendRegistrationToken",
            )

        private val URL_PERMIT_ALL =
            arrayOf(
                "/",
                "/error",
                "/version",
                "/cache/stat",
                "/user/info",
                "/user/search",
                "/user/activateAccount",
                "/user/password/reset_request",
                "/user/password/reset",
                "/user/refresh",
                "/swagger-ui.html",
                "/scalar/**",
                "/v3/api-docs/**",
                "/swagger-ui/**",
                "/arknights/level",
                "/arknights/level/v2",
                "/arknights/level/v2/version",
                "/copilot/query",
                "/copilot/recommendations",
                "/set/query",
                "/set/get",
                "/copilot/get/**",
                "/copilot/rating",
                "/comments/query",
                "/comments/rating",
                "/copilot/ban",
                "/webhook/**",
            )

        private val URL_AUTHENTICATION_1 =
            arrayOf(
                "/copilot/delete",
                "/copilot/update",
                "/copilot/upload",
                "/copilot/status",
                "/comments/add",
                "/comments/delete",
                "/comments/status",
            )

        private val URL_AUTHENTICATION_2 =
            arrayOf(
                "/file/download/**",
                "/file/download/",
                "/file/disable",
                "/file/enable",
                "/file/upload_ability",
            )
    }
}
