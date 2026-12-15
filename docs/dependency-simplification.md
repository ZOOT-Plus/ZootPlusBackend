# 后端依赖精简与迁移取舍

先在 Spring MVC 上精简，不同时迁移框架。目标是让分页、业务错误、数据同步和缓存策略脱离 Spring，保留 Jdbi、Flyway、kotlinx.serialization 和协程。暂不替换 Spring Security，也不为只有一种实现的类统一加接口。

## 当前进度

- **已完成：依赖清理和出站 HTTP。** 已移除 MapStruct、pinyin4j、jdbi3-spring、Jackson 2 数据绑定、AspectJ 织入和 WebFlux。出站请求共用 JDK `HttpClient`，保留系统代理、30 秒读空闲超时和最多 20 个并发地图下载。
- **已完成：分页、工具和进程内缓存。** 分页使用 Kotlin 类型，关卡缓存直接使用 Caffeine。
- **已完成：作业备份。** 改用 GitHub REST，移除 JGit、SSH Agent 和 Bouncy Castle。
- **已完成：共享状态。** 保留 Valkey，使用阻塞式 `valkey-java` 连接池，移除 Spring Data Redis、Spring Data Commons、Lettuce 和 Netty。
- **下一步：错误契约。** 先用 MockMvc 固定现有响应，再处理 Hutool、认证与文档生成。

### 仍需保留的行为

- Jackson 3 仍使用 [2.x annotations](https://github.com/FasterXML/jackson-annotations#readme)，不要整组排除 `com.fasterxml`。SpringDoc 使用 Jackson 注解，运行时由 kotlinx.serialization 解析；旧请求的 `type` 缺失或为 null 时按 PRTS 处理。
- [Spring MVC 挂起端点](https://docs.spring.io/spring-framework/reference/languages/kotlin/coroutines.html)仍需 `kotlinx-coroutines-reactor`。移除前应通过真实 MVC 分派验证 `WebhookController` 和 `SystemController.test`。
- 删除或转私有后同步失效首页缓存，避免旧内容继续可见。代理式 `@Async` 会让 Kotlin final 属性绕过目标对象，曾使 `RedisCache.expire` 从 60 秒变成 0。若改为异步，先让旧缓存不可读，再用显式 `Executor` 清理。
- 关卡同步只在整批成功后记录 SHA，失败项下次重试。SHA 只编码一次且不过期。启动回填通过 `setCacheIfAbsent` 抢占 24 小时窗口，返回 true 才表示本次抢占成功。
- 内部分页从 0 开始。响应里的 `page` 在关注、粉丝和站内信中为从 1 开始的当前页，在评论和作业集中为总页数。
- 关卡列表和模糊匹配分开缓存，写入 5 分钟后过期，模糊匹配也缓存未命中。v2 快照按 `lite` 分两份，`withSize` 在缓存外投影。每份快照的版本与数据来自同一次查询，写入 1 小时后过期；收到 `ArkLevelsSyncedEvent` 同步失效并预热两份。

### 待确认

- `level_keyword` 未命中时，`CopilotService.queriesCopilot` 用 `document` 筛选 `stage_name`。未传 `document` 会丢失关卡筛选。需决定返回空页还是按原关卡词查询。
- 客户端中断下载关卡列表时，是否降低 `AsyncRequestNotUsableException` 的日志级别？
- 删除或转私有时最多扫描三遍 Redis 键空间。按实际键数测量写请求延迟后再决定是否调整。
- **限流另议。** 原 `@AccessLimit` 没有接口使用，移除后应用层仍无通用请求限流。验证码重发按邮箱冷却，校验原密码的改密操作间隔至少 10 分钟；浏览去重不限制请求。先核对 CDN 和 nginx 的实际规则，再评估登录失败及验证码错误尝试的次数限制。

## 作业备份：GitHub Git 数据 REST 接口

`maa-copilot.backup` 默认指向 [ZOOT-Plus/zoot-plus-store](https://github.com/ZOOT-Plus/zoot-plus-store) 的 `main` 分支。`username` 和 `email` 同时指定 Git 作者与提交者，默认 `maacopilotbot <copilot@maa.plus>`，与令牌所属账号无关。

按模板通过 `COPILOT_BACKUP_TOKEN` 注入 `backup.token`，使用仅限该仓库的[细粒度令牌](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/managing-your-personal-access-tokens)（Contents: write）。不复用下载令牌或 Webhook 密钥。旧的 `dir` 和 SSH 密钥不再使用，切换前检查工作树是否有未推送的提交。

`CopilotBackupTask` 只查询近 60 天上传或删除的作业，不是完整快照。专用仓库中以 `<作业 ID>.json` 命名的普通文件视为备份：分类变更时移除旧路径，删除或转私有时按 ID 清理，窗口外或关卡未匹配的公开作业保持原样。删除当前文件不会抹掉 Git 历史。

递归[读树](https://docs.github.com/en/rest/git/trees#get-a-tree)被截断时逐层读取。[批量建树](https://docs.github.com/en/rest/git/trees#create-a-tree)以旧树为基准，删除项显式传 `"sha": null`。无差异不提交，只[快进更新分支](https://docs.github.com/en/rest/git/refs#update-a-reference)。更新失败时重读分支头确认结果，不强推。定时任务与 Webhook 共用单机互斥，受理不等于备份成功。

上线前仍需在实际目标仓库核对树大小、单批变更数和请求体字节数，确认分支保护及 API 配额允许写入。

## 共享状态：先保留 Valkey

服务器约 4 GB 内存，由应用、PostgreSQL、Valkey 和 nginx 共享。已有 Valkey 时，换存储不一定节省整机内存。**去掉 Spring Data Redis 和停用 Valkey 是两个决定。** 先按用途区分可丢缓存和需要原子更新的状态，不建立通用 PostgreSQL 键值表。

| 当前用途 | 若停用 Valkey |
| --- | --- |
| 邮件验证码、发送间隔 | 用普通 PostgreSQL 表。按邮箱原子抢占过期窗口；校验值和有效期后用同一条 `DELETE … RETURNING` 消费，错误验证码不能消耗正确码，并发只能成功一次。 |
| 作业及作业集 1 小时浏览去重 | 若允许重启或驱逐后重复计数，单实例可用有容量上限的 Caffeine；需跨进程去重时再评估带过期时间的 UNLOGGED 表。 |
| 首页前三页与作业 ID 集合 | 单实例可用有界 Caffeine。保留查询条件隔离、热度刷新及删除/转私有失效；多实例必须解决跨实例失效。 |
| 近期评分变化量 Top 100 | 当前 Lua 原子累加、续期和裁剪，定时任务读取后清理。不是按当前评分排序。改 SQL 要保留窗口语义，避免刷新时丢失并发增量。 |
| 关卡同步 SHA、启动回填节流 | 允许重抓时可丢弃；若要求跨重启跳过已完成同步，使用普通表。任务成功后才推进标记，24 小时节流要原子抢占。 |

[UNLOGGED 表](https://www.postgresql.org/docs/18/sql-createtable.html)不是内存表。异常停机后会被清空，不复制到备用节点，仍需主动处理过期、清理、VACUUM 和连接池压力。只有确认 Valkey 可整体下线、可接受相应丢失语义且实测有收益时，才考虑新增持久化结构。

当前调用均为同步操作，直接使用 Lettuce 仍需 Netty。[valkey-java](https://valkey.io/clients/) 连接单机实例，沿用 `spring.data.redis` 下的 `host`、`port`、`username`、`password`、`database` 和 `ssl.enabled`。设置 `url` 时从 `redis://` 或 `rediss://` 地址读取主机、端口、凭据和库号。连接池最多 8 个连接，`connect-timeout` 和 `timeout` 默认均为 2 秒，后者也限制等待连接的时间。

## 错误契约与 Hutool

业务层复用并扩展 `MaaStatusCode`，将 `MaaResultException` 从响应 DTO 包移到业务层，携带稳定错误标识、可公开消息和可选原因。保留既有 10001–10004、10011 及其含义；新错误按业务情形命名，不从异常字符串推断，也不为每个异常建类。HTTP 层集中映射，认证过滤器与 MVC 共用同一规则。例如用户已存在仍是 `MAA_USER_EXISTS(10004)`，新接口将它映射到 HTTP 409，不把业务码也改成 409。

| 情形 | 新接口建议 HTTP 状态 | 旧接口兼容要求 |
| --- | --- | --- |
| 参数或 Schema 错误 | 400 | 保留可定位的字段或 JSON 行列号 |
| 未认证、无权限 | 401、403 | 区分身份与权限，保留既有认证响应 |
| 未找到、冲突、限流 | 404、409、429 | 区分任务忙、重复注册与验证码冷却，不复用文案作为标识 |
| 外部依赖暂不可用、内部错误 | 503、500 | 对外使用安全消息，原因留在服务端，不记录令牌或验证码 |

`MaaResult.status_code` 不是 HTTP 状态。当前 `GlobalExceptionHandler` 可以把冲突返回为 HTTP 200 + `status_code=409`，而安全过滤器直接写 HTTP 401/403。先用 MockMvc 固定两层结果及 `message/data` 的缺省行为，不能顺手把所有旧接口改为 4xx。逐个迁移可预期的业务拒绝后，再取消把所有 `IllegalStateException` 映射为 400 的兜底。

Hutool 按功能退出，不换成另一个工具包：

- **邮件**：用 [Jakarta Mail + Angus](https://eclipse-ee4j.github.io/angus-mail/) 替代 `MailUtil` 和旧 `javax.mail`，保留多账号轮换、TLS、HTML 模板、验证码同步发送与评论异步通知。验证码使用 `SecureRandom` 生成六位大写字母数字串。
- **敏感词**：先固定白名单正则、停用字符（特别是 `/()`）、重叠命中及对象序列化行为，再选择小型词树实现。不能简单替换为逐词 `contains`。
- **JWT**：优先评估 [Nimbus JOSE + JWT](https://repo.maven.apache.org/maven2/com/nimbusds/nimbus-jose-jwt/10.11.1/nimbus-jose-jwt-10.11.1.pom)，不手写签名验证。[Auth0 java-jwt 4.6.2](https://repo.maven.apache.org/maven2/com/auth0/java-jwt/4.6.2/java-jwt-4.6.2.pom) 会重新引入 Jackson 2。旧 `JwtToken` 的 `iat/exp/nbf` 为毫秒，[标准](https://www.rfc-editor.org/rfc/rfc7519#section-2)为秒。先部署兼容读，再签发带明确版本的新格式；旧格式只接受到最后一枚旧令牌过期（刷新令牌默认 30 天，按实际配置）。固定允许的算法，验证签名、类型、时间、权限和改密失效，不能把旧毫秒值直接当秒。
- **命名**：替换 `SpringDocConfig` 的 `NamingCase` 时同时核对属性名和 required 列表，特别是缩写与数字；以实际 JSON 和生成规范一致为准。

## OpenAPI：显式注解取代 Therapi

**客户端兼容约束：** Kotlin 构造参数有默认值不代表响应会省略该字段。`encodeDefaults = true` 时，`ArkLevelInfo.width/height` 和 `CopilotInfo.like/dislike/ratingLevel/ratingRatio/status` 始终返回，须保留显式必填标记，否则生成的 TypeScript 客户端会使编辑器、评分和创建页类型检查失败。v2 关卡尺寸仍可省略。

只把对客户端有用的文字写成 Swagger 注解，内部实现原因保留在 KDoc。控制器用 `@Operation`、`@ApiResponse` 和 Swagger 的 `@RequestBody`（与 Spring 同名，使用导入别名），模型用 `@Schema`，构造参数属性用 `@field:Schema`。

移除 Therapi 前后分别运行 `./gradlew generateSpec`。对比摘要、描述、响应和请求体说明，再核对必填性、可空性、snake_case、PRTS/VIDEO 判别映射和响应结构。注意 `CopilotSetStatus` 的描述还会传播到查询参数和模型属性。

替换完成后再移除 Therapi 运行库、scribe 处理器与 `src/openapi` 中的 `SpringDocJavadocConfiguration`。KAPT 还用于 Spring Boot 配置元数据；是否放弃配置提示单独决定。保留线上 Scalar 和 `/v3/api-docs`。

## 何时比较框架

在相同容器资源限制、数据库、数据集和预热条件下，分别记录冷启动至就绪、空闲与同步峰值 RSS、请求 p95、数据库连接等待和镜像大小。就绪探针要排除 `GET /` 主动延迟的 1 秒。JAR 变小不代表 RSS 同比例下降。若精简后仍不满足资源目标，再用相同的查询、鉴权、后台同步负载比较 Ktor 与 Quarkus，不以空应用启动时间选型。

偏好 Kotlin 协程与显式装配时先试 Ktor；希望沿用 Jakarta Validation、声明式配置与调度时先试 Quarkus JVM。原生镜像另行评估 Jdbi SQL Object、Kotlin 反射和 FreeMarker 资源兼容性。
