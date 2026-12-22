# Spring Boot → Ktor 迁移指南

**已决定迁到 Ktor，目标平台为 JDK 25 JVM**。保留现有业务、数据库、客户端及部署契约，不要求 GraalVM Native Image 或 Kotlin/Native 兼容。

选型优先考虑协程支持、实测性能和内存占用。优先选 Kotlin 生态的库、工具链和 Ktor 插件，也可以用更合适的 JVM 库。条件相近时，比较新增一个带鉴权、校验、文档和测试的接口需要维护多少代码，而不是依赖数或迁移 diff 大小。

## 从哪里接手

- 正式分支 `feature/migrate-ktor`，迁移前基线 `a0bb25a`（2.1.1，Spring Boot 4.2.0）。在当前分支继续，不要重置到实验提交。先看 `git status -sb` 和 `git log`，按下列验收条件找第一个未完成的阶段。
- `research/ktor` 基于 `9c661e4`。本机相邻工作树 `../ZootPlusBackend-ktor/bench/framework/` 有**未提交**的 CIO 启动、查询和压测样例，仅供参考。它只接收四个参数、固定匿名、未实现关卡筛选，仍用 Spring 的编译期注解。不要合并或依赖该目录；正式实现复用当前 `CopilotService.queriesCopilot`。
- 这次不重做认证、时区、关卡筛选或缓存失效策略。实现与文档冲突时先复现，保留现有协议，把需要决策的差异记在[待确认事项](pending-decisions.md)。

## 迁移顺序与验收

1. **冻结基线**。用下面的独立工作树生成契约。先补 Spring 行为样例，再把同一组请求和断言用于 Ktor；除成功响应外，覆盖参数错误、身份差异、缓存头和失败时的副作用。写请求用各自重置的测试库和 Valkey，不能对生产双写。
2. **走通首批路由**。在同一项目保留可运行的 Spring 入口，增加独立 Ktor 入口，先不切发布。用实验版本 JDK 25、Kotlin 2.5、Ktor 3.6.3 CIO 起步。接通配置、Flyway、连接池、JSON、错误处理和认证。用 `testApplication` 验证下表，真实 CIO 进程验证压缩、启动和停机。**三条路由的运行行为和离线 OpenAPI 都能对齐后**再批量迁移。
3. **按控制器迁移**。先完成用户与认证、作业与作业集，再迁评论、关注、消息、关卡、推荐、系统和 Webhook。每组复用业务实现，逐个核对 HTTP 方法、路径、身份、参数、响应、文档和写入结果。两入口过渡期保持 Spring 契约可生成，单独对比已迁移的 Ktor 操作；用 `generateSpec` 的完整操作集查漏，不只统计文件数。
4. **接管后台任务和发布**。验证启动回填、定时任务、关机及回滚，再切换默认入口和 `generateSpec`。删除旧控制器、Servlet/Security 过滤器、SpringDoc、Boot 自动装配和相关测试替身。检查 `main`、`test`、`openapi` 三个 source set，替换 Spring BOM 提供的隐式版本后再移除 Gradle 插件。最终以打包产物启动、全量契约与四客户端对比、串行压测通过为准。

| 首批路由 | 验收重点 |
| --- | --- |
| `GET /version` | 无需登录，构建版本、Git 信息、时间格式与实际产物一致 |
| `GET /copilot/query` | 可选身份、参数别名、首页缓存与第 4 页查库、私有作业隔离、弱 ETag |
| `POST /copilot/upload` | 要求权限 `1`，未登录时先拒绝再解析请求体；验证多态校验、生成 ID、作业与干员写入 |

### 可重建的基线

在仓库根目录执行。两侧用相同的本地版本，不传随提交数变化的 `-PbuildRef`。只在隔离环境启动旧服务，显式覆盖数据源、Valkey 和外部服务配置；仓库默认 `application.yml` 指向非本机数据库。

```sh
base=$(mktemp -d)
git worktree add --detach "$base/spring" a0bb25a
(cd "$base/spring" && ./gradlew test generateClients)
# 切换生成器后，在迁移分支对比
./gradlew ktlintFormat
./gradlew test ktlintCheck generateClients
jq -S . "$base/spring/build/docs/swagger.json" > "$base/before.json"
jq -S . build/docs/swagger.json > "$base/after.json"
diff -u "$base/before.json" "$base/after.json"
# C# README 的 inputSpec 包含工作树绝对路径
diff -ru -I '^inputSpec: /.*/build/docs/swagger\.json$' "$base/spring/build/clients" build/clients
./gradlew dependencies --configuration runtimeClasspath
# 完成对比并确认无需保留基线后
git worktree remove "$base/spring"
```

基线实测：236 个测试通过，OpenAPI 3.1.0、53 个操作、76 个 schema。数字只用于排查漏项。逐项解释差异，尤其是生成的 TS Fetch、C#、C++、Rust 方法签名和模型；按 [openapi.yml](../.github/workflows/openapi.yml) 再做版本与 TypeScript 类型检查。后续每批改动都运行格式化、全量测试，触及契约就重做对比。

## 首批路由必须验证的行为

下列文件名指 Spring 基线，删除旧实现后可在上述工作树查阅。判断线上行为时同时看安全过滤器、控制器和服务；OpenAPI 注解不是权限规则。

### 参数、序列化与错误

- `/copilot/query`：Spring MockMvc 实测 `orderBy`、`levelKeyword`、`uploaderId`、`copilotIds` 也接受各自的蛇形别名；两种同传时驼峰优先。生成的 TS 客户端发驼峰，压测用 `order_by`。`copilotIds` 支持重复参数和逗号列表。`onlyFollowing` 不识别 `only_following`；`desc=0` 为 false。不要把 JSON 命名规则套到查询串。保留 DTO 默认值，服务会在分页归一化**之前**用请求的 `hashCode()` 生成首页缓存键。
- 用 Ktor `ContentNegotiation` 接入 `SerializationConfig` 的 HTTP Json：基于 `defaultJson` 加 SnakeCase，省略 null、编码默认值、忽略未知字段，沿用时间序列化器和北京时间格式。Valkey 和原始游戏数据仍用原来的 `defaultJson`。保留 `MaaResult<T>` 的具体类型，分别测 `Unit`、空数据、泛型列表，避免把已编码字符串再编码一次。
- 可沿用独立 Jakarta Validation 实现，显式校验请求体、查询和路径参数；`RequestValidation` 不会自动复刻 MVC 绑定。检查 `@BindParam`、字段约束、自定义评分与 JSON Schema。作业 `type` 缺失或为 null 按 PRTS，VIDEO 走另一份 schema，错误保留行列号。
- 作业查询上限按[待确认事项](pending-decisions.md)中的实测行为处理，不沿用 Ktor 实验样例的 HTTP 400。
- `StatusPages` 按 [ErrorContractTest](../src/test/kotlin/plus/maa/backend/handler/ErrorContractTest.kt)、`handler/ErrorResponse.kt` 和 `GlobalExceptionHandler` 映射。**HTTP 状态与正文 status_code 分开断言**：登录失败是 200/401，非法 JSON 是 200/400，安全层未认证和拒绝是 401/401、403/403。保留错误文案、空字段省略及日志脱敏；不要将所有异常都转成 HTTP 400，也不要吞掉协程取消。

### 认证与权限

- 以 `config/security/SecurityConfig.kt` 的匹配顺序为准：仅匿名、公开但可识别用户、指定权限、其余默认要求登录。登录、注册、发送注册验证码是**仅匿名**。公开路由遇到无效 Bearer 时原过滤器继续匿名；受保护路由必须拒绝。验证无令牌、过期、权限不足及合法令牌。权限来自 `0..user.status`，不是单一角色。
- 用 Ktor `Authentication` 接入已有 Nimbus `JwtService`，替换 Spring 认证类型；从请求提取主体、权限和可信代理下的客户端 IP，显式传给服务。不要跨挂起点依赖 `SecurityContextHolder`、`RequestContextHolder` 或把当前用户存进单例。测试两用户并发、匿名浏览/评分、`uploaderId=me`、仅关注及私有作业隔离。
- `/comments/rating` 标有 `@RequireJwt` 却允许匿名按 IP 评分。匿名 `GET /copilot/ban?copilotId=101&status=ENABLED` 通过过滤器后由控制器要求身份，实测返回 200/401；匿名 `POST /copilot/upload` 则由安全层返回 401/401。
- 保留原密钥、HS256、短密钥兼容、`auth`/`refresh` 区分、旧版毫秒与 v2 秒级时间戳（含 `iat_ms`）和 `standard-tokens-from`。常规请求不查用户表；刷新时查用户、改密时间并重算权限，5 分钟内复用刷新令牌。用旧令牌和旧 BCrypt 密码验证双向切换；新密码按 UTF-8 最多 72 字节，先校验再消费验证码。
- `/webhook/**` 不要求 JWT，但必须按 `WebhookController` 校验 `X-API-Key`。覆盖未配置、错误、任务禁用/已运行和接受备份（HTTP 202、空响应体），不要套统一成功包装。

### OpenAPI 与客户端

- 现有 `src/openapi/.../GenerateOpenApi.kt` 用 SpringDoc 扫描控制器。优先试 `ktor-server-routing-openapi` 的路由描述与 Kotlin 序列化 schema，按需用 Ktor 编译器插件。先验证三条样例的参数、泛型和多态；缺失的契约显式补齐。路由注册与数据库/任务启动分离，保留无需启动服务器或连接数据库的 `generateSpec`、`generateClients`，以及线上 `/v3/api-docs`、`/scalar`。旧 spec 只作对照，不能靠复制它通过验收。
- 对照 `config/doc/SpringDocConfig.kt` 和 `OpenApiRequiredFieldsTest`：保留标签、说明、operationId（含 `modifyStatus` 与 `modifyStatus_1`）、安全方案、属性和 required 的蛇形名、可空与可省略的差异、PRTS/VIDEO 映射、数值型 `coverage` 枚举。无数据的 `MaaResult` 不能让 TS 导入不存在的 Null 模型。

## 协程与运行时

### 协程编排，Java 虚拟线程隔离阻塞 IO

- 路由和后台任务使用结构化并发，原生挂起调用直接执行。应用级共享 `val blockingIo = Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher()`，用 `withContext(blockingIo)` 包住同步 Jdbi/Hikari、valkey-java、SMTP 等阻塞调用。迁移时一并检查 `ArkLevelService` 的 `Dispatchers.IO` 和备份任务的 `Thread.startVirtualThread { runBlocking { … } }`，避免脱离应用作用域。
- 虚拟线程不限制并发，也不保证取消协程就能停止阻塞调用。保留连接池和驱动超时，按下游容量限制并发，验证超时、取消后能归还连接。BCrypt、推荐计算等 CPU 密集工作用有界并行度，避免占满服务线程。
- **事务**：整段 `jdbi.useTransaction` 在同一阻塞调用内完成，DAO 由同一 handle attach，事务内不挂起、不并发共享 handle。以 `replaceOperators`、评分等实际事务验证末条 SQL 失败时前序写入回滚。仓库测试继续继承 `TestDbSupport`，使用真实 PostgreSQL 与服务逻辑。

### 出站 HTTP

`GithubRepository` 的异步 JDK HttpClient 可换为 Ktor Client。复用应用级客户端，挂起请求不再包虚拟线程。用 `GithubRepositoryTest` 和本地 HTTP 服务验证所选引擎：

- 保留系统代理、30 秒连接超时和 30 秒**读空闲**超时。持续收到数据的下载可以超过 30 秒；停发数据要超时，取消后要释放连接。
- 保留关卡下载并发上限 20。读取时限制响应大小（API 20 MiB，原始文件按 `maxBytes`，错误详情最多 4 KiB），避免先整包读入再检查。原始文件请求不携带 GitHub API 令牌，跨域重定向也不得转发令牌。
- 用同批大文件对比耗时与峰值 RSS 后决定是否替换。列表压测不经过出站 HTTP，不能据此选择客户端。

### 生命周期和调度

- **生命周期**：用构造注入或 Ktor DI 集中装配。校验配置 → Hikari → Flyway 迁移成功 → Jdbi 插件、仓库与服务 → 接流量和启动任务。迁移失败中止启动并释放已建资源。将 `FlywayWiringTest` 的 Spring 类存在性断言替换为实际空库启动与重复启动验证；已有库基线规则见 [README](../README.md#部署)。
- **任务**：请求工作归请求作用域，备份、关卡同步、推荐重建和异步通知归应用生命周期。用受监督的子任务隔离失败，保留防重入、失败重试和 finally 解锁。停机先停调度、排空请求，限时等待或取消后台任务，再关闭 HTTP 客户端、Valkey、Hikari，最后关闭 `blockingIo`。验证码发送结果影响请求成败，不能和评论通知一起改成异步即成功。
- **调度**：查 `task/` 和 `OperatorRecommendationService` 的所有 `@Scheduled`，保持六字段 cron、`Asia/Shanghai`、`-` 停用语义。地图同步停用不等于停用启动修复与每日回填。保留整批成功才推进 SHA、`ArkLevelsSyncedEvent` 触发 V2 快照失效与预热、推荐构建失败沿用旧快照。验证取消、并发触发和重启。

## 上线前核对与回滚

- HTTP：按 `CorsConfig` 核对预检和凭据，验证代理头、压缩、表单及上传大小限制。用 `ConditionalHeaders` 等插件配合现有策略，验证弱 ETag、gzip、`If-None-Match` 命中返回 304 空体。`MaaEtagHeaderFilterRegistrationBean` 只覆盖关卡 V1 和作业列表；列表成功时用 `private, max-age=3, must-revalidate`，推荐用 `no-store`。关卡 V2 用快照版本作弱 ETag，`LevelCachePolicy` 读取**原始查询串**，版本、参数顺序和拼写都匹配才缓存一年，否则 60 秒。
- 配置与资源：对照 `application.yml`、`application-template.yml` 和外置 `application-prod.yml`，验证覆盖优先级、连字符键、环境变量、端口、Valkey URL/TLS/超时、日志滚动和密钥缺失时的行为。打包后检查 Flyway SQL、Lua、词表、邮件模板及 JSON Schema。不得把本地配置或真实令牌打入产物。
- 发布：可采用 Gradle `application` + `installDist`。若替代 `bootJar`，同步修改 [发布工作流](../.github/workflows/release.yaml)、Dockerfile、Compose、systemd、README 及旧的 `--spring.profiles.active=prod` 启动方式。核对默认 8848 与 Compose 映射 8080。保留 `baseVersion`、`buildRef`、Git 信息、`META-INF/build-info.properties`、`/version` 和客户端版本一致性。
- 灰度：先在隔离环境验证新旧版本能互读令牌、缓存和持久化数据。保留旧镜像与配置，任一时间只允许一套后台任务和写入路径生效。出现权限、契约或数据异常时停新任务、切回旧进程和流量。本次不要求改表，不改已发布 Flyway 脚本。

## 如何复测迁移收益

除完整 Spring 外均只实现列表查询。Ktor 样例用的是 `Dispatchers.IO`，**以下数据不代表虚拟线程方案**。迁移后用相同查询链路复测。常规组为串行绑核重测中位数，AOT 首响来自另一轮同机实验；首响从创建进程计至首次成功返回第 4 页，内存为进程 RSS（MiB）。

| 服务 | 首响 | 空闲 | 首页 100 并发 | 第 4 页 100 并发 | JDK 25 AOT 首响 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 完整 Spring | 4.08 s | 281 | 463 | 518 | 2.39 s |
| 同范围 Spring | 2.25 s | 220 | 400 | 454 | 1.15 s |
| Ktor CIO | 1.30 s | 179 | 315 | 415 | 0.61 s |
| Quarkus 4 | 1.50 s | 201 | 335 | 523 | 0.79 s |

- 同范围 Spring/Ktor 增量编译约 0.60/0.64 s，查库吞吐约 430/418 RPS。主要收益在启动、空闲和缓存路径；数据库负载下不能假设换协程就能提速。生产约 4 GB 内存还要供 PostgreSQL、Valkey、nginx 使用，最终要对比**两个完整应用**的持续与峰值 RSS、P95、吞吐和 GC。
- 同一隔离数据集（实验为 PostgreSQL 18、Valkey 9、41,718 份公开作业），`/copilot/query?limit=10&desc=true&order_by=hot&page=1` 与 `page=4` 分开测。校验正文、缓存命中、Valkey 连接池等待超时和回退查库次数。两页响应大小不同，不能把页间差额归因于缓存。100 并发，首批后预热 4 秒，再分两个 12 秒窗口，至少三次独立启动、轮换顺序；预热期与稳定期分报。
- 禁止并行子任务干扰压测。上次 i7-12700H：JVM 绑独立性能核线程 2、4（避开 3、5），客户端 8、Valkey 10、PostgreSQL 12–19、PG 转发 6；G1、`-XX:ActiveProcessorCount=2 -Xms64m -Xmx512m`。换机先核对拓扑。编译另用 0、2、6、8，复用预热后的 Gradle/Kotlin daemon；发生重启或热限频后重测受影响的对照。
- **AOT 是可选发布优化**。JDK 25 用相同 JDK 构建、classpath、Jar 和 JVM 参数，在隔离环境以 `-XX:AOTCacheOutput=app.aot` 训练（实验为 3,200 次首页、800 次查库），正常退出生成缓存，再以 `-XX:AOTCache=app.aot` 启动。用 `-XX:AOTMode=on` 验证确实加载。应用、依赖或 JDK 更新后重建；生产保留无缓存启动方式。[JEP 483](https://openjdk.org/jeps/483) 加速类加载和链接，[JEP 515](https://openjdk.org/jeps/515) 回放方法画像。Ktor 样例训练约 8.6 秒、文件约 67 MiB，同轮查库 RSS 426 → 440 MiB，不能把它当作稳定降内存的手段。
