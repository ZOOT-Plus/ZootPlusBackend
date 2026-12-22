# ZootPlusBackend

ZOOT Plus 后端，使用 Kotlin 2.5、JDK 25、Ktor、PostgreSQL 18 和 Valkey（或 Redis）。

## 本地开发

1. 准备 PostgreSQL 数据库和 Valkey 或 Redis，可参考 [开发环境配置](dev-docker/docker-compose.yml)。
2. 将 [配置模板](src/main/resources/application-template.yml) 复制到项目根目录，命名为 `application-dev.yml`，填入本地连接信息和 JWT 密钥。
3. 运行 `./gradlew run --args="--spring.profiles.active=dev"`，打开 [Scalar](http://127.0.0.1:8848/scalar) 调试接口。Windows 下用 `gradlew.bat` 替代 `./gradlew`。

关卡同步默认停用。需要关卡数据时，配置 `maa-copilot.task-cron.ark-level`，同步后可将 cron 改回 `"-"`。默认匿名访问 GitHub，需要认证时将 `maa-copilot.github.token` 设为 `Bearer <token>`。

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

运行 `./gradlew installDist`，将 `build/install/zoot-plus-backend` 整个目录复制到装有 Java 25 的服务器。按[配置模板](src/main/resources/application-template.yml) 准备工作目录下的 `./application-prod.yml` 或 `./config/application-prod.yml`。以下路径与 [systemd 示例](systemd/zoot.service) 一致：

```sh
cd /opt/zoot
./zoot-plus-backend/bin/zoot-plus-backend --spring.profiles.active=prod
```

[systemd 示例](systemd/zoot.service) 使用动态用户，工作目录只读，滚动日志写入 `/var/log/zoot/`。请确保服务可读取配置文件，勿将密钥文件设为全局可读。

沿用 `spring.*` 配置键，无需 Spring 运行时。先加载工作目录和 `config/` 的 `application.yml`，再加载指定 profile 的配置（也支持 `.yaml`）。环境变量、JVM 系统属性、`--键=值` 依次覆盖文件。可用 `--spring.config.location=file:/绝对路径/application-prod.yml` 替换默认搜索路径。包内模板不参与运行时配置；缺少数据源或 JWT 密钥时启动失败。

**Docker**：运行 `installDist` 后可用 `docker build -t zoot-plus-backend .` 构建镜像。镜像默认使用 prod，监听 `0.0.0.0:8848`。

[Compose 示例](docker/docker-compose.yml) 使用已发布镜像，只读挂载 `docker/application-prod.yml`，数据库和 Redis 主机分别填 `db`、`redis`。首次部署请替换示例密码和 JWT 密钥，限制数据库与 Redis 端口的外部访问。运行 `docker compose -f docker/docker-compose.yml up -d`，宿主机沿用 8080，可用 `ZOOT_PORT` 修改。

升级前保留旧发布包或镜像、配置和 JWT 密钥。切换或回滚时先停当前实例，再启动目标版本，避免两套后台任务同时运行。Compose 可用 `ZOOT_TAG` 指定镜像标签。

Flyway 启动时自动执行[迁移脚本](src/main/resources/db/migration/)。空库无需初始化。

**已有业务表但没有 `flyway_schema_history` 的数据库**：先备份并核对表结构与 V1 的差异。确认可跳过 V1 后，仅首次启动时设置 `spring.flyway.baseline-on-migrate: true` 和 `spring.flyway.baseline-version: 1`。建立基线不会修正表结构差异。

## 交流

QQ 群：724540644
