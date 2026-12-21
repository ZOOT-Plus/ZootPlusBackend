# ZootPlusBackend

ZOOT Plus 后端，使用 Kotlin 2.5、JDK 25、Spring Boot 4、PostgreSQL 18 和 Valkey（或 Redis）。

## 本地开发

1. 准备 PostgreSQL 数据库和 Valkey 或 Redis，可参考 [开发环境配置](dev-docker/docker-compose.yml)。
2. 将 [application-template.yml](src/main/resources/application-template.yml) 复制为同目录下的 `application-dev.yml`，填入连接信息。
3. 运行 `./gradlew bootRun`，打开 [Scalar](http://127.0.0.1:8848/scalar) 调试接口。Windows 下用 `gradlew.bat` 替代 `./gradlew`。

关卡同步默认停用。需要关卡数据时，配置 `maa-copilot.task-cron.ark-level`，同步后可将 cron 改回 `"-"`。默认匿名访问 GitHub，需要认证时将 `maa-copilot.github.token` 设为 `Bearer <token>`。

- `./gradlew test` 使用嵌入式 PostgreSQL，无需外部数据库。
- 作业搜索优先使用 [zhparser](docs/zhparser-migration.md)，不可用时降级为标题和详情的子串匹配。
- [干员养成推荐](docs/operator-recommendations.md)

## OpenAPI 与客户端

`./gradlew generateSpec` 生成 `build/docs/swagger.json`。需要四种客户端时运行 `./gradlew generateClients`，输出到 `build/clients/`。两者都不需要启动服务或配置数据库。

JAR、`/version`、OpenAPI 和客户端共用 [gradle.properties](gradle.properties) 中的 `baseVersion`：

| 构建来源 | 版本 |
| --- | --- |
| 本地 | `<baseVersion>-local` |
| `dev` / `main` | `<baseVersion>-alpha.<提交数>` / `<baseVersion>-beta.<提交数>` |
| 推送 `v*` 标签 | 去掉前缀 `v`，例如 `v2.1.0` → `2.1.0` |

提交数取自 `git rev-list --count HEAD`。推送版本标签会发布 Docker 镜像和 TypeScript 客户端，无需创建 GitHub Release。发布后需手动更新 `baseVersion`。手动运行客户端工作流只生成构件，不发布。

安装 TypeScript 客户端：`npm install github:ZOOT-Plus/zoot-plus-client-ts#dev`。可将 `#dev` 换成 `#main` 或已发布的版本标签。

## 部署

运行 `./gradlew bootJar`，将 `build/libs/` 下生成的可执行 JAR 复制为 `app.jar`。在运行目录将配置模板复制为 `application-prod.yml`，填写生产配置后执行：

```sh
java -jar app.jar --spring.profiles.active=prod
```

Flyway 启动时自动执行[迁移脚本](src/main/resources/db/migration/)。空库无需初始化。

**已有业务表但没有 `flyway_schema_history` 的数据库**：先备份并核对表结构与 V1 的差异。确认可跳过 V1 后，仅首次启动时设置 `spring.flyway.baseline-on-migrate: true` 和 `spring.flyway.baseline-version: 1`。建立基线不会修正表结构差异。

## 交流

QQ 群：724540644
