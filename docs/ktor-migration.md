# Spring Boot → Ktor 迁移与兼容性验收

运行入口是 [KtorApplication.kt](../src/main/kotlin/plus/maa/backend/ktor/KtorApplication.kt)（JDK 25、CIO）。Ktor 在包内默认配置上叠加本地文件或 `-config=` 指定的外置 HOCON 文件，Spring 基线仍用 YAML。构建、启动与配置迁移见 [README](../README.md#部署)。

以 `a0bb25a`（2.1.1，Spring Boot 4.2.0）为迁移前基线。`research/ktor` 只实现了部分匿名列表查询，不用于验收。文档与旧行为冲突时先在隔离环境复现，把需要单独决策的差异记入[待确认事项](pending-decisions.md)，不要顺带改变协议。

## 重建基线

在仓库根目录执行。对比两端时使用同一 `baseVersion`，不要传随提交数变化的 `-PbuildRef`。核对路径、方法和 operationId，再检查模型及客户端差异；不要求复现 SpringDoc 的输出。

```sh
set -e
base=$(mktemp -d)
git worktree add --detach "$base/spring" a0bb25a
(cd "$base/spring" && ./gradlew test generateClients bootJar)
./gradlew ktlintFormat
./gradlew test ktlintCheck generateClients installDist
python3 - "$base/spring/build/docs/swagger.json" build/docs/swagger.json <<'PY'
import json, sys
def operations(path):
    with open(path) as spec:
        return {(url, method, op["operationId"]) for url, item in json.load(spec)["paths"].items() for method, op in item.items()}
old, new = map(operations, sys.argv[1:])
assert old == new, old ^ new
PY
# C# README 的 inputSpec 包含工作树绝对路径。
diff -ru -I '^inputSpec: /.*/build/docs/swagger\.json$' --exclude=openapi.yaml "$base/spring/build/clients" build/clients || test $? -eq 1
./gradlew dependencies --configuration runtimeClasspath
./gradlew dependencies --configuration testRuntimeClasspath
```

基线是 OpenAPI 3.1.0、53 个操作、76 个 schema。数量只能查漏；还要比较 TS Fetch、C#、C++、Rust 方法签名与模型，按 [openapi.yml](../.github/workflows/openapi.yml) 检查版本和 TypeScript 类型。`runtimeClasspath` 和 `testRuntimeClasspath` 都不应再包含 Spring、SpringDoc 或 Tomcat。

**旧工作树的默认数据源不是本机数据库。** 只在隔离环境启动发布包，显式指定外置配置，禁用真实邮件和备份。用 `--spring.config.location=file:/…` 替换 Spring 默认配置时，需在外置文件里重设原有的压缩、500 KiB multipart 限制和 30 KiB 表单限制。写请求使用从同一快照恢复的独立数据库和 Valkey，禁止对生产双写。

完成发布包对比并停止服务后，执行 `git worktree remove "$base/spring"`。

## HTTP 兼容性

行为断言见 [RoutesContract](../src/test/kotlin/plus/maa/backend/http/RoutesContract.kt) 和 [KtorRoutesTest](../src/test/kotlin/plus/maa/backend/http/KtorRoutesTest.kt)。下面提到的旧过滤器和控制器可在基线工作树查阅。

### 参数、序列化与错误

- `/copilot/query`：`orderBy`、`levelKeyword`、`uploaderId`、`copilotIds` 也接受各自的蛇形别名；两种同传时驼峰优先。生成的 TS 客户端发驼峰，压测用 `order_by`。`copilotIds` 支持重复参数和逗号列表。`onlyFollowing` 不识别 `only_following`；`desc=0` 为 false。不要把 JSON 命名规则套到查询串。保留 DTO 默认值，服务会在分页归一化**之前**用请求的 `hashCode()` 生成首页缓存键。
- `ContentNegotiation` 使用 `httpJson`，基于 `defaultJson` 加 SnakeCase，省略 null、编码默认值、忽略未知字段，沿用北京时间格式。Valkey 和原始游戏数据仍用 `defaultJson`。根接口 `/` 也返回 `status_code`。
- 路由显式绑定与校验。核对旧 `@BindParam`、字段约束、自定义评分与 JSON Schema。作业 `type` 缺失或为 null 按 PRTS，VIDEO 走另一份 schema，错误保留行列号。上传须先校验权限 `1`，再解析请求体。验证生成 ID、作业及干员写入，拒绝时不能留下数据。
- 作业查询上限按[待确认事项](pending-decisions.md)中的实测行为处理，不沿用 Ktor 实验样例的 HTTP 400。
- `StatusPages` 与认证插件分开处理业务和安全错误。**HTTP 状态与正文 status_code 分开断言**：登录失败是 200/401，非法 JSON 是 200/400，未认证和拒绝是 401/401、403/403。未匹配的路径或方法由 Ktor 路由返回 HTTP 404 或 405，不触发登录失效。日志须脱敏，不要吞掉协程取消。

### 认证与权限

- 对照基线的 `config/security/SecurityConfig.kt`：仅匿名、公开但可识别用户、指定权限、其余默认要求登录。登录、注册、发送注册验证码是**仅匿名**。公开路由遇到无效 Bearer 时继续匿名；受保护路由必须拒绝。验证无令牌、过期、权限不足及合法令牌。权限来自 `0..user.status`，不是单一角色。
- Ktor `Authentication` 调用 Nimbus `JwtService`。从当前请求取身份、权限和客户端 IP，显式传给服务，不能跨挂起点依赖线程局部变量。测试两用户并发、匿名浏览/评分、`uploaderId=me`、仅关注及私有作业隔离。
- `/comments/rating` 允许匿名按 IP 评分，`/user/batch` 必须登录。匿名 `GET /copilot/ban?copilotId=101&status=ENABLED` 返回 200/401；匿名 `POST /copilot/upload` 则由安全层返回 401/401。
- 保留原密钥、HS256、短密钥兼容、`auth`/`refresh` 区分、旧版毫秒与 v2 秒级时间戳（含 `iat_ms`）和 `standard-tokens-from`。常规请求不查用户表；刷新时查用户、改密时间并重算权限，5 分钟内复用刷新令牌。用旧令牌和旧 BCrypt 密码验证双向切换；新密码按 UTF-8 最多 72 字节，先校验再消费验证码。
- `/webhook/**` 不要求 JWT，但必须校验 `X-API-Key`。覆盖未配置、错误、任务禁用/已运行和接受备份（HTTP 202、空响应体），不要套统一成功包装。

### OpenAPI 与客户端

- 在 Ktor 路由上用 `.doc<T>` 声明操作，参数和描述与路由一起维护。`generateSpec` 只注册路由，不监听端口、不连接数据库；线上 `/v3/api-docs` 共用同一份生成逻辑，`/scalar` 使用包内静态资源。
- `ApiModels` 从 Kotlin 类型、DTO 的 `@Schema` 和校验注解生成模型。检查 operationId（含 `modifyStatus` 与 `modifyStatus_1`）、安全方案、属性和 required 的蛇形名、可空与可省略的差异、PRTS/VIDEO 映射及数值型 `coverage` 枚举。无数据的 `MaaResult` 不能让 TS 导入不存在的 Null 模型。

## 协程与运行时

- 阻塞 IO 统一使用应用级虚拟线程调度器 `blockingIo`，覆盖 Jdbi/Hikari、valkey-java 和 SMTP。原生挂起调用直接执行。验证码须等邮件发送成功后再缓存；评论通知异步发送，并发上限为可用 CPU 数的两倍。
- 虚拟线程不限制并发，也不保证取消协程就能停止阻塞调用。保留连接池和驱动超时，按下游容量限制并发，验证超时、取消后能归还连接。BCrypt、推荐计算等 CPU 密集工作用有界并行度，避免占满服务线程。
- **事务**：整段 `jdbi.useTransaction` 在同一阻塞调用内完成，DAO 由同一 handle attach，事务内不挂起、不并发共享 handle。以 `replaceOperators`、评分等实际事务验证末条 SQL 失败时前序写入回滚。仓库测试继续继承 `TestDbSupport`，使用真实 PostgreSQL 与服务逻辑。

### 出站 HTTP

`GithubRepository` 沿用共享的异步 JDK HttpClient。若替换为 Ktor Client，用 `GithubRepositoryTest` 和本地 HTTP 服务验证：

- 保留系统代理、30 秒连接超时和 30 秒**读空闲**超时。持续收到数据的下载可以超过 30 秒；停发数据要超时，取消后要释放连接。
- 保留关卡下载并发上限 20。读取时限制响应大小（API 20 MiB，原始文件按 `maxBytes`，错误详情最多 4 KiB），避免先整包读入再检查。原始文件请求不携带 GitHub API 令牌，跨域重定向也不得转发令牌。
- 用同批大文件对比耗时与峰值 RSS 后决定是否替换。列表压测不经过出站 HTTP，不能据此选择客户端。

### 生命周期和调度

- **生命周期**：`configureBackend` 校验配置，创建 Hikari，等 Flyway 迁移成功再装配仓库与服务。迁移失败中止启动并释放资源。空库启动、重启及数据可读性见 [FlywayWiringTest](../src/test/kotlin/plus/maa/backend/repository/FlywayWiringTest.kt)。
- **任务**：请求工作归请求作用域，备份、关卡同步、推荐重建和异步通知归应用生命周期。用受监督的子任务隔离失败，保留防重入、失败重试和 finally 解锁。停机先停调度、排空请求，限时等待或取消后台任务，再关闭 HTTP 客户端、Valkey、Hikari，最后关闭 `blockingIo`。
- **调度**：`BackgroundTasks.kt` 按 `Asia/Shanghai` 解析六字段 cron，`-` 表示停用。地图同步停用不等于停用启动修复与每日回填。保留整批成功才推进 SHA、`ArkLevelsSyncedEvent` 触发 V2 快照失效与预热、推荐构建失败沿用旧快照。验证取消、并发触发和重启。

## 上线前核对与回滚

- HTTP：核对跨域预检、凭据、代理头、压缩及上传。作业列表和关卡 V1 在压缩前生成弱 ETag，`If-None-Match` 命中返回 304 空体。列表成功时用 `private, max-age=3, must-revalidate`，推荐用 `no-store`。关卡 V2 用快照版本作弱 ETag，`LevelCachePolicy` 读取**原始查询串**，版本、参数顺序和拼写都匹配才缓存一年，否则 60 秒。
- 配置与资源：对照[公共配置](../src/main/resources/application.conf)和外置配置，验证本地与线上覆盖互斥、指定文件不存在时拒绝启动、端口、Valkey URL/TLS/超时、日志滚动和密钥缺失时的行为。打包后检查 Flyway SQL、Lua、词表、邮件模板及 JSON Schema。不得把本地配置或真实令牌打入产物。
- 发布：[发布工作流](../.github/workflows/release.yaml) 使用 `installDist` 目录，而非单独的 JAR。用实际启动脚本和容器核对 `-config=/app/application-prod.conf`、默认端口 8848 与 Compose 映射 8080。确认 `META-INF/build-info.properties`、`/version` 的版本与 Git 信息、客户端版本和构建来源一致。
- 灰度：先在隔离环境验证新旧版本能互读令牌、缓存和持久化数据。保留旧镜像与配置，任一时间只允许一套后台任务和写入路径生效。出现权限、契约或数据异常时停新任务、切回旧进程和流量。这次切换没有数据库迁移，不需要回滚表结构。

## 如何复测迁移收益

只比较两个完整发布包。首响从创建进程计至首次成功返回第 4 页，两秒后取空闲 RSS。生产约 4 GB 内存还要供 PostgreSQL、Valkey、nginx 使用，需同时比较持续与峰值 RSS、P95、吞吐和 GC 暂停，不能用缓存命中结果推断数据库性能。

- 同一隔离数据集（实验为 PostgreSQL 18、Valkey 9、41,718 份公开作业），`/copilot/query?limit=10&desc=true&order_by=hot&page=1` 与 `page=4` 分开测。校验正文、缓存命中、Valkey 连接池等待超时和回退查库次数。两页响应大小不同，不能把页间差额归因于缓存。100 并发，首批后预热 4 秒，再分两个 12 秒窗口，至少三次独立启动、轮换顺序；预热与采样分报，按第二窗口的中位数比较。
- 禁止并行子任务干扰压测。上次 i7-12700H：JVM 绑独立性能核线程 2、4（避开 3、5），客户端 8、Valkey 10、PostgreSQL 12–19、PG 转发 6；G1、`-XX:ActiveProcessorCount=2 -Xms64m -Xmx512m`。换机先核对拓扑。编译另用 0、2、6、8，复用预热后的 Gradle/Kotlin daemon；发生重启或热限频后重测受影响的对照。
- **AOT 是可选发布优化**。JDK 25 用相同 JDK 构建、classpath、Jar 和 JVM 参数，在隔离环境以 `-XX:AOTCacheOutput=app.aot` 训练（实验为 3,200 次首页、800 次查库），正常退出生成缓存，再以 `-XX:AOTCache=app.aot` 启动。用 `-XX:AOTMode=on` 验证确实加载。应用、依赖或 JDK 更新后重建；生产保留无缓存启动方式。[JEP 483](https://openjdk.org/jeps/483) 加速类加载和链接，[JEP 515](https://openjdk.org/jeps/515) 回放方法画像。Ktor 样例训练约 8.6 秒、文件约 67 MiB，同轮查库 RSS 426 → 440 MiB，不能把它当作稳定降内存的手段。
