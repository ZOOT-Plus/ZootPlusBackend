# 部署与运维

## 部署

**从 Spring Boot 升级**：先看[生产配置迁移](ktor-migration.md#生产配置迁移)，按线上实际值新建 `application-prod.conf`。不要直接改名旧 YAML，也不要更换 JWT 密钥。使用 Docker 时还要更新配置挂载、启动参数和端口映射。

运行 `./gradlew installDist`，将 `build/install/zoot-plus-backend` 整个目录复制到装有 Java 25 的服务器。生产配置单独存放，启动时用 Ktor 的 `-config=` 指定一个外置 HOCON 文件：

```sh
cd /opt/zoot
./zoot-plus-backend/bin/zoot-plus-backend -config=/etc/zoot/application-prod.conf
```

`-config=` 指定的文件替代 `application-local.conf`，同样只需写与公共配置不同的值。文件不存在、缺少数据库连接信息或 JWT 密钥时启动失败。Valkey 可配置 `valkey.host`、`valkey.port`，或用 `valkey.url` 同时指定地址、凭据和库号。

[systemd 示例](../systemd/zoot.service) 用 `LoadCredential` 将 `/etc/zoot/application-prod.conf` 提供给动态用户。可将密钥写在此文件中，权限设为 `root:root 0600`。日志写到 `/var/log/zoot/`，可用 `LOGGING_FILE_NAME`、`LOGGING_MAX_HISTORY` 和 `LOGGING_CLEAN_HISTORY_ON_START` 调整路径及滚动策略。

**Docker**：运行 `installDist` 后可用 `docker build -t zoot-plus-backend .` 构建镜像。将生产配置只读挂载到 `/app/application-prod.conf`，容器内监听 `0.0.0.0:8848`。

[Compose 示例](../docker/docker-compose.yml) 默认挂载 `docker/application-prod.conf`，可用 `ZOOT_CONFIG` 指定其他文件。新建库的配置示例：

```hocon
database.jdbcUrl = "jdbc:postgresql://db:5432/postgres"
database.password = "<数据库密码>"
zoot.jwt.secret = "<JWT 密钥>"
valkey.host = "redis"
```

`POSTGRES_PASSWORD` 只传给 PostgreSQL 容器。新建库时将其设为与 `database.password` 相同的值；已有库沿用原库名和密码。限制数据库与 Redis 端口的外部访问。运行 `docker compose -f docker/docker-compose.yml up -d`，宿主机端口默认 8080，可用 `ZOOT_PORT` 修改。

升级前保留旧发布包或镜像、配置和 JWT 密钥。切换或回滚时先停当前实例，再启动目标版本，避免两套后台任务同时运行。Compose 可用 `ZOOT_TAG` 指定镜像标签。

Flyway 启动时自动执行[迁移脚本](../src/main/resources/db/migration/)。空库无需初始化。

**已有业务表但没有 `flyway_schema_history` 的数据库**：先备份并核对表结构与 V1 的差异。确认可跳过 V1 后，仅首次启动时设置 `flyway.baselineOnMigrate = true` 和 `flyway.baselineVersion = "1"`。建立基线不会修正表结构差异。

## 关卡同步

关卡同步默认停用。需要关卡数据时，配置 `zoot.taskCron.arkLevel`，同步后可将 cron 改回 `"-"`。默认匿名访问 GitHub，需要认证时将 `zoot.github.token` 设为 `Bearer <token>`。

## 作业备份

在服务端外置配置中打开 `zoot.backup.disabled = false`，设置 `zoot.backup.token`（目标仓库有 Contents 读写权限的专用令牌，不带 `Bearer ` 前缀），核对 `zoot.backup.uri` 和 `zoot.backup.branch`（默认 `ZOOT-Plus/zoot-plus-store` 的 `main`）。分支须已存在并允许直接更新。无需本地 Git 工作目录。

以下接口复用关卡同步的 `zoot.webhook.levelSyncApiKey`，不要将密钥放在 URL 中。全量不依赖 cron，增量仍由 `zoot.taskCron.copilotUpdate` 或 `POST /webhook/copilots/sync` 触发。

```sh
curl -i -X POST -H "X-API-Key: ${WEBHOOK_API_KEY}" http://127.0.0.1:8848/webhook/copilots/backup/full
curl -sS -H "X-API-Key: ${WEBHOOK_API_KEY}" http://127.0.0.1:8848/webhook/copilots/backup/status
```

- 全量接口仅 HTTP `202` 表示已受理；`409` 表示已有备份运行，`503` 表示备份未启用或配置不完整。鉴权失败沿用 Webhook 的 `status_code`：`401` 密钥错误或缺失，`404` 未配置密钥。
- 在同一实例查询 `data.full` 和 `data.state`（`IDLE`、`RUNNING`、`SUCCEEDED`、`FAILED`）。成功后看 `scanned`、`written`、`removed`、`unclassified`、全量的 `preserved_orphans`（保留的孤立 ID 数）；有变更才返回 `commit`。状态和互斥仅限本实例。
- 增量扫描近 60 天上传、更新或删除的作业，全量不限时间。仅发布 `PUBLIC` 且 `delete=false` 的原文；无法定位关卡时归入 `未分类/`。清理同 ID 的旧路径、私有和删除标记为 true 或 NULL 的文件，保留数据库缺行的 Git 副本。不回写数据库，也不改写 Git 历史。
- Git Tree 每批最多 200 项变更，连续建树至少间隔 1 秒。遇到 GitHub 明确返回的建树超时（422）或请求过大（413），本轮自动减半拆批，只重试未成功的部分。单项仍失败、参数错误或限流时停止，排查后重新触发。
- 所有批次成功后才创建一次提交并非强制更新分支。中途建树失败不会发布部分备份。

## OpenAPI 与版本发布

默认提供 `/scalar` 和 `/v3/api-docs`。在生产配置中设置 `apiDocs.enabled = false` 并重启，即可关闭这两个入口及 Scalar 静态资源，不影响离线生成。

`./gradlew generateSpec` 生成 `build/docs/swagger.json`。需要四种客户端时运行 `./gradlew generateClients`，输出到 `build/clients/`。两者都不需要启动服务或配置数据库。

发布包、`/version`、OpenAPI 和客户端共用 [gradle.properties](../gradle.properties) 中的 `baseVersion`：

| 构建来源 | 版本 |
| --- | --- |
| 本地 | `<baseVersion>-local` |
| `dev` / `main` | `<baseVersion>-alpha.<提交数>` / `<baseVersion>-beta.<提交数>` |
| 推送 `v*` 标签 | 去掉前缀 `v`，例如 `v2.1.0` → `2.1.0` |

提交数取自 `git rev-list --count HEAD`。推送版本标签会发布 Docker 镜像和 TypeScript 客户端，无需创建 GitHub Release。发布后需手动更新 `baseVersion`。手动运行客户端工作流只生成构件，不发布。

安装 TypeScript 客户端：`npm install github:ZOOT-Plus/zoot-plus-client-ts#dev`。可将 `#dev` 换成 `#main` 或已发布的版本标签。

### 作业治理与用户管理

V7 将用户的旧数字 `status` 拆分为 `activated`（邮箱激活状态）与 `role`（`USER` / `ADMIN`），独立记录封禁 ID。旧数字大于零迁移为已激活；所有旧账户默认 USER，避免从旧权限数字推断管理员资格。管理员初始化由数据库维护者显式执行（请先核对用户 ID）：

```sql
UPDATE "user" SET role = 'ADMIN' WHERE user_id = <管理员用户ID> AND activated = TRUE AND ban_id IS NULL;
```

先备份数据库；V7 改变表结构，不应仅回滚旧二进制。管理员通过已认证的 `POST /admin/users/{id}/ban`（JSON `{"reason":"原因"}`）和 `POST /admin/users/{id}/unban` 处置普通用户。封禁不改变邮箱激活字段；管理员不能封禁其他管理员。封禁与作业/作业集软删除为同一事务，记录在 `user_ban` 和 `user_ban_item`；解封只恢复本次封禁涉及的内容。无需清理 Redis 或修改 JWT 密钥。旧签名仍可验证，但权限与封禁状态由当前数据库记录决定。
