# 后端依赖精简与迁移取舍

先在 Spring MVC 上精简，不同时迁移框架。目标是让分页、业务错误、数据同步和缓存策略脱离 Spring，保留 Jdbi、Flyway、kotlinx.serialization 和协程。暂不替换 Spring Security，也不为只有一种实现的类统一加接口。

## 当前进度

- **已完成：依赖清理和出站 HTTP。** 已移除 MapStruct、pinyin4j、jdbi3-spring、Jackson 2 数据绑定、AspectJ 织入和 WebFlux。出站请求共用 JDK `HttpClient`，保留系统代理、30 秒读空闲超时和最多 20 个并发地图下载。
- **已完成：分页、工具和进程内缓存。** 分页使用 Kotlin 类型，关卡缓存直接使用 Caffeine。
- **已完成：作业备份。** 改用 GitHub REST，移除 JGit、SSH Agent 和 Bouncy Castle。
- **已完成：共享状态。** 保留 Valkey，使用阻塞式 `valkey-java` 连接池，移除 Spring Data Redis、Spring Data Commons、Lettuce 和 Netty。
- **已完成：错误契约。** 业务错误不依赖 Spring，MVC 和安全过滤器共用错误映射，保留旧接口的 HTTP 状态和响应体。
- **已完成：邮件和验证码。** 使用 Jakarta Mail 和 Angus SMTP，移除 `hutool-extra` 和旧 `javax.mail`。验证码由 `SecureRandom` 生成。
- **已完成：敏感词。** 用 Kotlin 前缀树替代 `hutool-dfa`。
- **已完成：移除 Hutool。** JWT 改用 Nimbus，OpenAPI 属性名和必填列表复用 kotlinx.serialization 的 `SnakeCase`。
- **已完成：移除 Therapi。** OpenAPI 说明改用显式 Swagger 注解，保留 Scalar 和 `/v3/api-docs`。
- **已完成：移除 KAPT。** 不再生成项目的 Spring Boot 配置元数据，IDE 可能缺少自定义配置提示，运行时绑定不变。
- **已完成：移除 Reactor，精简测试依赖。** 后台任务保留 Kotlin 协程。MockMvc 测试直接依赖 `spring-test`，用 kotlinx.serialization 校验 JSON 响应。
- **已完成：精简容器运行时。** 改用 BellSoft Liberica Alpine JRE 25，不含 `jcmd`、`jstack` 和 `jmap`。Compose 透传 `JAVA_TOOL_OPTIONS`（如 `-Xms64m -Xmx512m`），原有 `JAVA_OPTS` 配置需改名。Spring 参数仍通过 `command` 传入。
- **下一步：测量资源占用和请求延迟，再决定是否比较其他框架。**

### 仍需保留的行为

- 保留 FreeMarker 和 `jdbi3-freemarker`。邮件用 `.ftlh` 模板自动转义 HTML；作业集列表和计数共用一份动态筛选条件，参数值由 Jdbi 绑定。静态 SQL 不启用模板引擎。
- Jackson 3 仍使用 [2.x annotations](https://github.com/FasterXML/jackson-annotations#readme)，不要整组排除 `com.fasterxml`。SpringDoc 使用 Jackson 注解，运行时由 kotlinx.serialization 解析；旧请求的 `type` 缺失或为 null 时按 PRTS 处理。
- 关卡 Webhook 提交后台任务后立即返回 HTTP 200 空响应。`GET /` 通过 JDK `CompletableFuture` 异步延迟 1 秒返回。新增 [Spring MVC 挂起端点](https://docs.spring.io/spring-framework/reference/languages/kotlin/coroutines.html)会重新需要 Reactor 适配器。
- 删除或转私有后同步失效首页缓存，避免旧内容继续可见。代理式 `@Async` 会让 Kotlin final 属性绕过目标对象，曾使 `RedisCache.expire` 从 60 秒变成 0。若改为异步，先让旧缓存不可读，再用显式 `Executor` 清理。
- 关卡同步只在整批成功后记录 SHA，失败项下次重试。SHA 只编码一次且不过期。启动回填通过 `setCacheIfAbsent` 抢占 24 小时窗口，返回 true 才表示本次抢占成功。
- 内部分页从 0 开始。响应里的 `page` 在关注、粉丝和站内信中为从 1 开始的当前页，在评论和作业集中为总页数。
- 关卡列表和模糊匹配分开缓存，写入 5 分钟后过期，模糊匹配也缓存未命中。v2 快照按 `lite` 分两份，`withSize` 在缓存外投影。每份快照的版本与数据来自同一次查询，写入 1 小时后过期；收到 `ArkLevelsSyncedEvent` 同步失效并预热两份。

### 待确认

- **认证与时区（前后端另案处理，不在本分支）。** 改密后访问令牌最长仍有效 6 小时，刷新后旧令牌仍可用，禁用账号也能刷新。后续一并评估会话撤销、令牌存储、跨标签页刷新和 401 重试。后端返回不带时区的北京时间，浏览器按本地时间解析，可能误判过期；需统一时间点格式并核对其他客户端兼容性。
- `level_keyword` 未命中时，`CopilotService.queriesCopilot` 用 `document` 筛选 `stage_name`。未传 `document` 会丢失关卡筛选。需决定返回空页还是按原关卡词查询。
- 客户端中断下载关卡列表时，是否降低 `AsyncRequestNotUsableException` 的日志级别？
- 删除或转私有时最多扫描三遍 Redis 键空间。按实际键数测量写请求延迟后再决定是否调整。
- **限流另议。** 原 `@AccessLimit` 没有接口使用，移除后应用层仍无通用请求限流。验证码重发按邮箱冷却，校验原密码的改密操作间隔至少 10 分钟；浏览去重不限制请求。先核对 CDN 和 nginx 的实际规则，再评估登录失败及验证码错误尝试的次数限制。

## 作业备份：GitHub Git 数据 REST 接口

`maa-copilot.backup` 默认指向 [ZOOT-Plus/zoot-plus-store](https://github.com/ZOOT-Plus/zoot-plus-store) 的 `main` 分支。`username` 和 `email` 同时指定 Git 作者与提交者，默认 `maacopilotbot <copilot@maa.plus>`，与令牌所属账号无关。

在部署机的 `application-prod.yml` 中填写 `maa-copilot.backup.token`（不带 `Bearer` 前缀），并将 `maa-copilot.backup.disabled` 设为 `false`。如需定时备份，还要将 `maa-copilot.task-cron.copilot-update` 从 `"-"` 改为所需的 cron 表达式（北京时间）。Docker Compose 从 `docker/application-prod.yml` 只读挂载该文件。请勿提交含令牌的配置文件。

使用仅限备份仓库的[细粒度令牌](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/managing-your-personal-access-tokens)（Contents: write）。不复用下载令牌或 Webhook 密钥。旧的 `dir` 和 SSH 密钥不再使用，切换前检查工作树是否有未推送的提交。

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

## 错误契约与行为兼容

`MaaResultException` 携带 `MaaStatusCode`、可公开的消息和可选原因。枚举名标识业务情形，不能靠文案或数字区分。旧接口沿用原有 `status_code`，包括 10001–10004 和 10011。`handler/ErrorResponse.kt` 单独映射 HTTP 状态，例如 `MAA_USER_EXISTS` 对应 HTTP 409，业务码仍是 10004。

| 情形 | 新接口建议 HTTP 状态 | 旧接口兼容要求 |
| --- | --- | --- |
| 参数或 Schema 错误 | 400 | 保留可定位的字段或 JSON 行列号 |
| 未认证、无权限 | 401、403 | 区分身份与权限，保留既有认证响应 |
| 未找到、冲突、限流 | 404、409、429 | 区分任务忙、重复注册与验证码冷却，不复用文案作为标识 |
| 外部依赖暂不可用、内部错误 | 503、500 | 对外使用安全消息，原因留在服务端，不记录令牌或验证码 |

前端 `src/utils/zoot-plus-client.ts` 会把带认证头的 HTTP 401 视为令牌失效。旧接口的登录失败仍返回 HTTP 200 + `status_code=401`，安全过滤器则直接写 HTTP 401/403。`message` 或 `data` 为空时省略该字段。可预期的业务拒绝应显式抛出 `MaaResultException`，不向客户端透传内部异常消息。

- **邮件**：验证码同步发送，评论异步通知，两者共用发件账号轮换。配置 `starttls: true` 时，服务器不支持 STARTTLS 则发送失败，不回退到明文连接。
- **敏感词**：白名单正则命中区间两侧分开检测。B 站短链只豁免域名和短码，不豁免后续路径、参数或正文。纯 ASCII 字母数字词不能紧邻其他 ASCII 字母数字，因此 `usb` 不命中 `sb`，`你sb` 和 `s.b` 仍命中。半角 `/()` 不跳过。

### JWT 切换

只允许 HS256。`maa-copilot.jwt.secret` 按 UTF-8 编码，少于 32 字节时启动失败。升级期间保持密钥和两种令牌的有效期不变；更换密钥会使存量令牌失效。

先不设置 `maa-copilot.jwt.standard-tokens-from`，此时两种格式都能读，仍签发毫秒令牌。全部实例升级后，再统一设置未来的 UTC 切换时间。届时签发 `ver: 2`，`iat/exp/nbf` 使用[标准秒值](https://www.rfc-editor.org/rfc/rfc7519#section-2)，另用 `iat_ms` 保留改密校验需要的毫秒精度。

切换后保留该配置，不回退到只读毫秒的版本。旧令牌只接受切换前签发且未过期的，最长兼容窗口由两种有效期的较大值决定（默认 30 天）。

## OpenAPI 兼容性

**客户端兼容约束：** Kotlin 构造参数有默认值不代表响应会省略该字段。`encodeDefaults = true` 时，`ArkLevelInfo.width/height` 和 `CopilotInfo.like/dislike/ratingLevel/ratingRatio/status` 始终返回，须保留显式必填标记，否则生成的 TypeScript 客户端会使编辑器、评分和创建页类型检查失败。v2 关卡尺寸仍可省略。

只把对客户端有用的文字写成 Swagger 注解，内部实现原因保留在 KDoc。控制器用 `@Operation`、`@ApiResponse` 和 Swagger 的 `@RequestBody`（与 Spring 同名，使用导入别名），模型用 `@Schema`，构造参数属性用 `@field:Schema`。

调整注解前后用 `./gradlew generateSpec` 对比接口说明、必填性、可空性、snake_case、PRTS/VIDEO 判别映射和响应结构。`CopilotSetStatus` 的描述也会传播到查询参数和模型属性。

## 何时比较框架

在相同容器资源限制、数据库、数据集和预热条件下，分别记录冷启动至就绪、空闲与同步峰值 RSS、请求 p95、数据库连接等待和镜像大小。就绪探针要排除 `GET /` 主动延迟的 1 秒。JAR 变小不代表 RSS 同比例下降。若精简后仍不满足资源目标，再用相同的查询、鉴权、后台同步负载比较 Ktor 与 Quarkus，不以空应用启动时间选型。

偏好 Kotlin 协程与显式装配时先试 Ktor；希望沿用 Jakarta Validation、声明式配置与调度时先试 Quarkus JVM。原生镜像另行评估 Jdbi SQL Object、Kotlin 反射和 FreeMarker 资源兼容性。
