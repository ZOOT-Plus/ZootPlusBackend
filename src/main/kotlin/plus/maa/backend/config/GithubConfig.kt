package plus.maa.backend.config

import kotlinx.serialization.json.Json
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import plus.maa.backend.repository.GithubRepository

@Configuration
class GithubConfig {
    @Bean
    fun githubRepository(json: Json) = GithubRepository(json)
}
