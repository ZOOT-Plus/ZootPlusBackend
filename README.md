# ZootPlusBackend

ZOOT Plus 后端，使用 Kotlin 2.5、JDK 25、Ktor、PostgreSQL 18 和 Valkey（或 Redis）。

## 本地开发

1. 准备 PostgreSQL 数据库和 Valkey 或 Redis，可参考 [开发环境配置](dev-docker/docker-compose.yml)。
2. 在项目根目录新建 `application-local.conf`，只写与[公共配置](src/main/resources/application.conf)不同的值。例如：

   ```hocon
   database.jdbcUrl = "jdbc:postgresql://localhost:5432/zoot"
   database.password = "本地数据库密码"
   zoot.jwt.secret = "仅供本地调试的密钥"
   ```

3. 运行 `./gradlew run`，打开 [Scalar](http://127.0.0.1:8848/scalar) 调试接口。Windows 下用 `gradlew.bat` 替代 `./gradlew`。

无参数启动时，Ktor 先加载包内的 `application.conf`，再叠加工作目录下的 `application-local.conf`。上面三项必须写在外置配置中，不提交、不打包。默认数据库用户是 `postgres`，Valkey 在 `127.0.0.1:6379`。

关卡同步默认停用。需要关卡数据时，配置 `zoot.taskCron.arkLevel`，同步后可将 cron 改回 `"-"`。默认匿名访问 GitHub，需要认证时将 `zoot.github.token` 设为 `Bearer <token>`。

- `./gradlew test` 使用嵌入式 PostgreSQL，无需外部数据库。
- 作业搜索优先使用 [zhparser](docs/zhparser-migration.md)，不可用时降级为标题和详情的子串匹配。
- [干员养成推荐](docs/operator-recommendations.md)

## OpenAPI 与客户端

`./gradlew generateSpec` 生成 `build/docs/swagger.json`。需要四种客户端时运行 `./gradlew generateClients`，输出到 `build/clients/`。两者都不需要启动服务或配置数据库。

发布包、`/version`、OpenAPI 和客户端共用 [gradle.properties](gradle.properties) 中的 `baseVersion`：

| 构建来源 | 版本 |
| --- | --- |
| 本地 | `<baseVersion>-local` |
| `dev` / `main` | `<baseVersion>-alpha.<提交数>` / `<baseVersion>-beta.<提交数>` |
| 推送 `v*` 标签 | 去掉前缀 `v`，例如 `v2.1.0` → `2.1.0` |

提交数取自 `git rev-list --count HEAD`。推送版本标签会发布 Docker 镜像和 TypeScript 客户端，无需创建 GitHub Release。发布后需手动更新 `baseVersion`。手动运行客户端工作流只生成构件，不发布。

安装 TypeScript 客户端：`npm install github:ZOOT-Plus/zoot-plus-client-ts#dev`。可将 `#dev` 换成 `#main` 或已发布的版本标签。

## 部署

运行 `./gradlew installDist`，将 `build/install/zoot-plus-backend` 整个目录复制到装有 Java 25 的服务器。生产配置单独存放，启动时用 Ktor 的 `-config=` 指定一个外置 HOCON 文件：

```sh
cd /opt/zoot
./zoot-plus-backend/bin/zoot-plus-backend -config=/etc/zoot/application-prod.conf
```

`-config=` 指定的文件替代 `application-local.conf`，同样只需写与公共配置不同的值。文件不存在、缺少数据库连接信息或 JWT 密钥时启动失败。Valkey 可配置 `valkey.host`、`valkey.port`，或用 `valkey.url` 同时指定地址、凭据和库号。

**从旧版升级**：不再读取 YAML、Spring profile 或自动映射 `SPRING_*`。迁移 `spring.datasource.*` 到 `database.*`（`url` 改为 `jdbcUrl`，连接池参数直接使用 HikariCP 属性名）、`spring.data.redis.*` 到 `valkey.*`（`ssl.enabled` 改为 `ssl`）、`spring.flyway.*` 到 `flyway.*`、`maa-copilot.*` 到 `zoot.*`。字段名用小驼峰，超时按毫秒填写。核对邮件账户、定时任务和 Webhook 密钥，保留原 JWT 密钥及令牌切换时间。

[systemd 示例](systemd/zoot.service) 用 `LoadCredential` 将 `/etc/zoot/application-prod.conf` 提供给动态用户。可将密钥写在此文件中，权限设为 `root:root 0600`。日志写到 `/var/log/zoot/`，可用 `LOGGING_FILE_NAME`、`LOGGING_MAX_HISTORY` 和 `LOGGING_CLEAN_HISTORY_ON_START` 调整路径及滚动策略。

**Docker**：运行 `installDist` 后可用 `docker build -t zoot-plus-backend .` 构建镜像。将生产配置只读挂载到 `/app/application-prod.conf`，容器内监听 `0.0.0.0:8848`。

[Compose 示例](docker/docker-compose.yml) 默认挂载 `docker/application-prod.conf`，可用 `ZOOT_CONFIG` 指定其他文件。新建库的配置示例：

```hocon
database.jdbcUrl = "jdbc:postgresql://db:5432/postgres"
database.password = "<数据库密码>"
zoot.jwt.secret = "<JWT 密钥>"
valkey.host = "redis"
```

`POSTGRES_PASSWORD` 只传给 PostgreSQL 容器。新建库时将其设为与 `database.password` 相同的值；已有库沿用原库名和密码。限制数据库与 Redis 端口的外部访问。运行 `docker compose -f docker/docker-compose.yml up -d`，宿主机端口默认 8080，可用 `ZOOT_PORT` 修改。

升级前保留旧发布包或镜像、配置和 JWT 密钥。切换或回滚时先停当前实例，再启动目标版本，避免两套后台任务同时运行。Compose 可用 `ZOOT_TAG` 指定镜像标签。

Flyway 启动时自动执行[迁移脚本](src/main/resources/db/migration/)。空库无需初始化。

**已有业务表但没有 `flyway_schema_history` 的数据库**：先备份并核对表结构与 V1 的差异。确认可跳过 V1 后，仅首次启动时设置 `flyway.baselineOnMigrate = true` 和 `flyway.baselineVersion = "1"`。建立基线不会修正表结构差异。

## 交流

QQ 群：724540644
