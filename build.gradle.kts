import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jlleitschuh.gradle.ktlint.reporter.ReporterType
import org.openapitools.generator.gradle.plugin.tasks.GenerateTask

plugins {
    application
    id("org.openapi.generator") version "7.28.0" apply false
    id("com.gorylenko.gradle-git-properties") version "4.0.1"

    val ktVersion = "2.5.0"
    kotlin("jvm") version ktVersion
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

application {
    applicationName = "zoot-plus-backend"
    mainClass.set("plus.maa.backend.ktor.KtorApplicationKt")
}

tasks.processResources {
    exclude("application.yml", "application.yaml", "application-*.yaml")
    exclude { it.name.startsWith("application-") && it.name.endsWith(".yml") && it.name != "application-template.yml" }
    val buildInfo = mapOf("version" to project.version)
    inputs.properties(buildInfo)
    filesMatching("META-INF/build-info.properties") { expand(buildInfo) }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

kotlin {
    compilerOptions {
        // Jdbi 的命名参数依赖 JVM 方法参数名。
        javaParameters.set(true)
        freeCompilerArgs.add("-Xjsr305=strict")
        jvmTarget = JvmTarget.JVM_25
    }
}

repositories {
    if (System.getenv("CI") != "true") {
        maven(url = "https://maven.aliyun.com/repository/public")
        maven(url = "https://maven.aliyun.com/repository/gradle-plugin")
    }
    mavenCentral()
}

dependencies {
    testImplementation("io.mockk:mockk:1.14.13")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    // 默认会拉取所有平台的 PostgreSQL 二进制包，测试只需当前平台。
    testImplementation("io.zonky.test:embedded-postgres:2.2.3") {
        exclude(group = "io.zonky.test.postgres")
    }
    testImplementation(zonkyBinaryArtifact())

    val ktorVersion = "3.6.3"
    listOf(
        "server-cio", "server-auth", "server-status-pages", "server-content-negotiation",
        "serialization-kotlinx-json", "server-compression", "server-conditional-headers", "server-cors",
        "server-routing-openapi", "server-auto-head-response",
    ).forEach { implementation("io.ktor:ktor-$it:$ktorVersion") }
    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")

    implementation(kotlin("reflect"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")

    implementation("io.github.oshai:kotlin-logging-jvm:8.0.7")
    runtimeOnly("ch.qos.logback:logback-classic:1.6.6")
    implementation("tools.jackson.dataformat:jackson-dataformat-yaml:3.1.9")
    implementation("io.swagger.core.v3:swagger-annotations:3.0.0")
    runtimeOnly("com.scalar.maven:scalar-core:0.8.0")
    implementation("org.hibernate.validator:hibernate-validator:9.1.6.Final")
    implementation("at.favre.lib:bcrypt:0.10.2")
    implementation("com.cronutils:cron-utils:9.2.1")

    implementation("com.zaxxer:HikariCP:7.1.0")
    implementation("org.flywaydb:flyway-database-postgresql:12.11.0")
    implementation(platform("org.jdbi:jdbi3-bom:3.55.0"))
    implementation("org.jdbi:jdbi3-core")
    implementation("org.jdbi:jdbi3-sqlobject")
    implementation("org.jdbi:jdbi3-kotlin")
    implementation("org.jdbi:jdbi3-kotlin-sqlobject")
    implementation("org.jdbi:jdbi3-postgres")
    implementation("org.jdbi:jdbi3-freemarker")
    implementation("org.jdbi:jdbi3-caffeine-cache")
    implementation("org.postgresql:postgresql:42.7.15")
    implementation("jakarta.mail:jakarta.mail-api:2.1.5")
    runtimeOnly("org.eclipse.angus:smtp:2.0.5")
    implementation("com.nimbusds:nimbus-jose-jwt:10.11.1")

    implementation("org.freemarker:freemarker:2.3.35")
    implementation("com.github.ben-manes.caffeine:caffeine:3.3.1")
    implementation("io.valkey:valkey-java:5.5.0")
    implementation("com.networknt:json-schema-validator:3.0.9")

    testImplementation(kotlin("test"))
}

val spec = layout.buildDirectory.file("docs/swagger.json").get().asFile
val generateSpec = tasks.register<JavaExec>("generateSpec") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("plus.maa.backend.ktor.GenerateOpenApiKt")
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
