# ZootPlusBackend

- Ktor 迁移、接口兼容性验收或框架性能复测前，先读 [迁移指南](docs/ktor-migration.md)。
- 改动后必须运行 `./gradlew ktlintFormat`。
- Flyway：`src/main/resources/db/migration/` 下已发布的迁移不可修改，后续变更追加 `V{n}__描述.sql`。优先幂等，安全性不确定时先问。
- 仓库测试继承 `TestDbSupport`，用内嵌 PostgreSQL 和 `XxxRepository(jdbi)`，服务依赖用 MockK，不启动 Spring。

## Jdbi

- 事务用 `jdbi.useTransaction`，所有操作共用同一 handle（DAO 用 `handle.attach`）。`onDemand` 不加入该事务，`@Transactional` 不覆盖 Jdbi。
- 仅动态 SQL 方法启用 `@UseFreemarkerEngine`。`@Define` 只供模板判断，SQL 参数另加 `@Bind`；可能有未使用的绑定时加 `@AllowUnusedBindings`。
- JSONB `List<Long>` 映射须兼容精确和协变两种类型，见 `CopilotSetRepository.kt`。
- 分页必须 `ORDER BY`；`IN` 参数为空时 DAO 直接返回空列表。

## 保持兼容

- `updateEntity`：仅 rating、copilot 有快照时按差异更新，其余全列更新。`ark_level` 用全列 upsert。
- `save()` 插入显式 ID 时不推进序列。
- `ArkLevelRepository.findByLevelIdFuzzy` 和 `CopilotSetService.query` 保留 `%`、`_` 通配语义；`UserService.search` 按字面匹配。
