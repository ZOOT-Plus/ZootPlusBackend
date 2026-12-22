import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jlleitschuh.gradle.ktlint.reporter.ReporterType
import org.openapitools.generator.gradle.plugin.tasks.GenerateTask

plugins {
    java
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
    id("org.openapi.generator") version "7.28.0"
    id("com.gorylenko.gradle-git-properties") version "4.0.1"

    val ktVersion = "2.5.0"
    kotlin("jvm") version ktVersion
    kotlin("plugin.spring") version ktVersion
    kotlin("plugin.serialization") version ktVersion

    id("org.jlleitschuh.gradle.ktlint") version "14.2.0"
}

group = "plus.zoot"
val baseVersion = providers.gradleProperty("baseVersion").get()
val buildRef = providers.gradleProperty("buildRef").orNull
version = when {
    buildRef == null -> "$baseVersion-local"

    buildRef.startsWith("refs/tags/") -> buildRef.removePrefix("refs/tags/").removePrefix("v")

    else -> {
        val channel = if (buildRef == "refs/heads/main") "beta" else "alpha"
        val count = providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }.standardOutput.asText.get().trim()
        "$baseVersion-$channel.$count"
    }
}
require(version.toString().matches(Regex("""[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?"""))) {
    "Expected a version like 2.1.0 or 2.1.0-rc.1, got $version"
}

springBoot {
    buildInfo {
        excludes.add("time")
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xjsr305=strict")
        jvmTarget = JvmTarget.JVM_25
    }
}

repositories {
    if (System.getenv("CI") != "true") {
        maven(url = "https://maven.aliyun.com/repository/public")
        maven(url = "https://maven.aliyun.com/repository/spring")
        maven(url = "https://maven.aliyun.com/repository/spring-plugin")
        maven(url = "https://maven.aliyun.com/repository/gradle-plugin")
    }
    mavenCentral()
}

dependencies {
    testImplementation("io.mockk:mockk:1.14.13")
    testImplementation("org.springframework:spring-test")

    // 默认会拉取所有平台的 PostgreSQL 二进制包，测试只需当前平台。
    testImplementation("io.zonky.test:embedded-postgres:2.2.3") {
        exclude(group = "io.zonky.test.postgres")
    }
    testImplementation(zonkyBinaryArtifact())

    implementation("org.springframework.boot:spring-boot-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")

    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")

    implementation("org.springdoc:springdoc-openapi-starter-webmvc-scalar:3.2.1")

    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test")

    implementation("io.github.oshai:kotlin-logging-jvm:8.0.7")

    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation(platform("org.jdbi:jdbi3-bom:3.55.0"))
    implementation("org.jdbi:jdbi3-core")
    implementation("org.jdbi:jdbi3-sqlobject")
    implementation("org.jdbi:jdbi3-kotlin")
    implementation("org.jdbi:jdbi3-kotlin-sqlobject")
    implementation("org.jdbi:jdbi3-postgres")
    implementation("org.jdbi:jdbi3-freemarker")
    implementation("org.jdbi:jdbi3-caffeine-cache")
    implementation("org.postgresql:postgresql:42.7.15")
    implementation("jakarta.mail:jakarta.mail-api")
    runtimeOnly("org.eclipse.angus:smtp")
    implementation("com.nimbusds:nimbus-jose-jwt:10.11.1")

    implementation("org.freemarker:freemarker:2.3.35")
    implementation("com.github.ben-manes.caffeine:caffeine:3.3.1")
    implementation("io.valkey:valkey-java:5.5.0")
    implementation("com.networknt:json-schema-validator:3.0.9")

    testImplementation(kotlin("test"))
}

// 过渡期保持 Ktor 入口和依赖在 Spring 的发布包之外。
val ktor = sourceSets.create("ktor") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[ktor.implementationConfigurationName].extendsFrom(configurations.implementation.get())
configurations[ktor.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())
configurations.testImplementation.get().extendsFrom(configurations[ktor.implementationConfigurationName])
dependencies {
    add(ktor.implementationConfigurationName, "tools.jackson.dataformat:jackson-dataformat-yaml:3.1.9")
    val ktorVersion = "3.6.3"
    listOf(
        "server-cio", "server-auth", "server-status-pages", "server-content-negotiation",
        "serialization-kotlinx-json", "server-compression", "server-conditional-headers", "server-cors",
        "server-routing-openapi",
    ).forEach { add(ktor.implementationConfigurationName, "io.ktor:ktor-$it:$ktorVersion") }
    testImplementation(ktor.output)
    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")
}

tasks.register<JavaExec>("runKtor") {
    classpath = ktor.runtimeClasspath
    mainClass.set("plus.maa.backend.ktor.KtorApplicationKt")
}

tasks.register<JavaExec>("generateKtorSpec") {
    val output = layout.buildDirectory.file("docs/ktor.json").get().asFile
    classpath = ktor.runtimeClasspath
    mainClass.set("plus.maa.backend.ktor.GenerateKtorSpecKt")
    args(output.absolutePath)
    outputs.file(output)
}

val openapi = sourceSets.create("openapi") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[openapi.implementationConfigurationName].extendsFrom(configurations.implementation.get())
dependencies {
    add(openapi.implementationConfigurationName, "org.springframework:spring-test")
}

val spec = layout.buildDirectory.file("docs/swagger.json").get().asFile
val generateSpec = tasks.register<JavaExec>("generateSpec") {
    classpath = openapi.runtimeClasspath
    mainClass.set("plus.maa.openapi.GenerateOpenApiKt")
    args(spec.absolutePath)
    outputs.file(spec)
}

val clients = mapOf("ts-fetch" to "typescript-fetch", "csharp" to "csharp", "cpp" to "cpp-restsdk", "rust" to "rust")
val clientTasks = clients.map { (client, generator) ->
    tasks.register<GenerateTask>("generate-$client-client") {
        dependsOn(generateSpec)
        generatorName.set(generator)
        inputSpec.set(spec.absolutePath)
        outputDir.set(layout.buildDirectory.dir("clients/$client-client"))
        configFile.set(file("client-config/$client.json"))
        additionalProperties.put(if (client == "ts-fetch") "npmVersion" else "packageVersion", project.version.toString())
        cleanupOutput.set(true)
    }
}

tasks.register("generateClients") {
    group = "openapi"
    dependsOn(clientTasks)
}

tasks {
    test {
        useJUnitPlatform()
        maxHeapSize = "1500m"
    }
}

gitProperties {
    failOnNoGitDirectory = false
    keys = listOf("git.branch", "git.commit.id", "git.commit.id.abbrev", "git.commit.time")
}

ktlint {
    version = "1.8.0"
    ignoreFailures = false

    reporters {
        reporter(ReporterType.PLAIN)
    }
}

configurations.named("ktlint") {
    // Spring 的依赖管理会把项目 Kotlin 版本套到 ktlint 的 compiler-embeddable 上，而 ktlint 的 PSI
    // 与 Kotlin 2.5 二进制不兼容（NoSuchFieldError）。固定为 ktlint 1.8.0 编译时使用的版本。
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin" && requested.name == "kotlin-compiler-embeddable") {
            useVersion("2.2.21")
        }
    }
}

/**
 * 使用构建平台的pg二进制
 *
 * zonky 的二进制命名规律：`embedded-postgres-binaries-os-arch`
 * os ∈ {linux, darwin, windows}，arch ∈ {amd64, arm64v8, i386, ppc64le}
 */
fun zonkyBinaryArtifact(): String {
    val os = System.getProperty("os.name").lowercase()
    val arch = System.getProperty("os.arch").lowercase()
    val platform = when {
        os.contains("linux") && (arch.contains("amd64") || arch.contains("x86_64")) -> "linux-amd64"
        os.contains("linux") && (arch.contains("aarch64") || arch.contains("arm64")) -> "linux-arm64v8"
        os.contains("linux") && arch.contains("86") -> "linux-i386"
        os.contains("linux") && arch.contains("ppc64") -> "linux-ppc64le"
        os.contains("mac") && (arch.contains("amd64") || arch.contains("x86_64")) -> "darwin-amd64"
        os.contains("mac") && (arch.contains("aarch64") || arch.contains("arm64")) -> "darwin-arm64v8"
        os.contains("win") && (arch.contains("amd64") || arch.contains("x86_64")) -> "windows-amd64"
        os.contains("win") && arch.contains("86") -> "windows-i386"
        else -> error("不支持的平台（zonky embedded-postgres）：os.name=${System.getProperty("os.name")}, os.arch=${System.getProperty("os.arch")}")
    }
    return "io.zonky.test.postgres:embedded-postgres-binaries-$platform:18.7.0"
}
