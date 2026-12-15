# zhparser 全文搜索迁移手册

## 1. 检索规则

PostgreSQL 18 使用 `chinese_zh` 对作业标题和详情分词，查询用 `plainto_tsquery`，所有词元均须命中，顺序不限。引号、`or` 和 `-` 不作为查询运算符。

### 1.1 词典

- [arknights.txt](../src/main/resources/arknights.txt) 每行 `词 1.0 1.0 n`，只追加、不重排。只收有助于搜索作业的干员名与绰号、关卡、职业、机制、练度、社区用语和 MAA 任务名。不收敌人、材料、剧情、技能或模组名等无关词条。
- 已能正确分词的词不重复添加。SCWS 优先匹配长词，添加 `变格凯尔希` 会使 `凯尔希` 漏检。连写导致错分时只补缺失段，例如为 `凯尔希思衡托` 补 `思衡托`。
- 更新后按第 5 节重建索引。用 `tsvector_to_array(to_tsvector('chinese_zh', 词))` 检查是否含完整词元，并对比真实语料的全文与字面命中数。中英文混排如 `D32钢` 可能拆分，需单独验证。

### 1.2 匹配边界

- `zhparser.multi_duality=on` 保留相邻双字，使 `挂机` 能命中 `挂机流`，但不能恢复三字以上的子串。长词查询也须命中拆出的双字。
- `zhparser.multi_zmain=on` 使 `望` 能命中 `希望`。只有停用字（如 `的`、`和`）的查询不产生词元，返回零条结果。
- 首次搜索时应用检查当前 schema 的 `chinese_zh` 并缓存结果。缺失时改为不区分大小写的子串匹配，`%` 和 `_` 按字面处理。降级查询不能使用全文索引，补建后须重启应用。

## 2. Flyway V4

[V4](../src/main/resources/db/migration/V4__zhparser_document_search.sql) 在扩展可用时创建分词配置和 GIN 索引，清理失效或表达式不匹配的同名索引。无扩展时跳过，后来安装扩展需按第 4 节补建。

索引和查询都给 ASCII 字母数字段补空格，避免 `H17` 在 `[H17-4]` 中被拆分。索引表达式必须与 `CopilotDocumentSearch.DOCUMENT_TSV` 一致。修改表达式必须删除旧索引再建，不能只用 `REINDEX`。

## 3. 线上数据库迁移步骤

以下示例假定数据库 Compose 服务名为 `database`，数据目录为 `./data/`，应用单独部署。执行前按实际部署替换服务名和路径。[仓库示例](../docker/docker-compose.yml) 使用 `db` 和 `../data/`。

### 3.1 预检

```bash
docker compose exec -T database sh -c 'echo "$PGDATA $PG_VERSION"'
cat ./data/18/docker/PG_VERSION
```

确认挂载目录中的集群版本为 18，且对应容器的 `PGDATA`。若只有旧布局 `./data/data/PG_VERSION`，先迁移目录，**不要直接换镜像**，否则可能初始化空库。

### 3.2 备份

```bash
docker compose stop <app服务名>   # 在应用 compose 目录执行
docker compose exec -T database pg_dumpall -U postgres > backup-$(date +%F).sql
docker compose stop database
sudo tar -czf ./data-backup-$(date +%F).tar.gz ./data
```

### 3.3 数据副本 dry-run

```bash
sudo cp -a ./data ./data-dryrun  # 复制完成前保持数据库停机
docker compose start database
cp src/main/resources/arknights.txt ./arknights.txt

docker run -d --name pg-zh-dryrun \
  -e POSTGRES_PASSWORD='与线上一致' \
  -v "$PWD/data-dryrun:/var/lib/postgresql" \
  -v "$PWD/arknights.txt:/usr/local/share/postgresql/tsearch_data/arknights.txt:ro" \
  -p 127.0.0.1:55432:5432 \
  docker.io/abcfy2/zhparser:18-alpine \
  postgres -c zhparser.extra_dicts=arknights.txt -c zhparser.multi_duality=on -c zhparser.multi_zmain=on

docker logs pg-zh-dryrun | grep -E 'Skipping initialization|ready to accept'
docker exec pg-zh-dryrun psql -U postgres -d <业务库名> -c 'SELECT count(*) FROM copilot;'
docker rm -f pg-zh-dryrun && sudo rm -rf ./data-dryrun
```

### 3.4 正式切换 PG 镜像

停止数据库后，参考[数据库服务配置](../docker/docker-compose.yml)替换镜像、挂载词典并设置 `command`。保留原集群的数据挂载、端口和连接配置。生产环境建议固定镜像摘要。

```bash
docker compose stop database && docker compose pull database && docker compose up -d database
docker compose logs database
docker compose exec -T database pg_isready -U postgres
```

确认日志包含 `Skipping initialization`，并核对业务库和表行数后再启动应用。

### 3.5 启动应用，执行 Flyway

若应用账号无扩展权限，先由超级用户在业务库执行 `CREATE EXTENSION IF NOT EXISTS zhparser;`。建索引会阻塞写入并占用磁盘，须预留维护窗口。大表可由 DBA 按 V4 的表达式预建有效的同名并发索引，建索引时按第 5 节关闭并行。

启动应用前核对迁移历史。V4 已执行但当时没有扩展时，按第 4 节补建。曾用过未发布的拆分版迁移时，先核对索引定义，`flyway repair` 不会重建索引。

### 3.6 验证与检索回归

```sql
-- 1) 参数、词典与映射校验
SHOW zhparser.multi_duality;
SHOW zhparser.multi_zmain;
SELECT to_tsvector('chinese_zh', '挂机流');  -- 应同时含 '挂机流' 与 '挂机'
SELECT to_tsvector('chinese_zh', '希望');    -- 应含单字 '望'
SELECT * FROM ts_debug('chinese_zh', '阿米娅 危机合约 挂机流');
SELECT plainto_tsquery('chinese_zh', '精二');       -- 应保留数词“二”
SELECT plainto_tsquery('chinese_zh', '阿米娅挂机'); -- 应包含“阿米娅”和“挂机”

SELECT t.alias, m.maptokentype
FROM pg_ts_config_map m
JOIN pg_ts_config c ON c.oid = m.mapcfg
JOIN pg_ts_parser p ON p.prsname = 'zhparser'
JOIN LATERAL ts_token_type(p.oid) t ON t.tokid = m.maptokentype
WHERE c.cfgname = 'chinese_zh'
ORDER BY t.alias; -- 应包含 a,d,e,i,l,m,n,r,t,v

-- 2) 关卡号 / 字母数字归一化回归（选库中已有的关卡号进行对照）
WITH q AS (
    SELECT plainto_tsquery('chinese_zh', regexp_replace('H17', '([A-Za-z0-9]+)', ' \1 ', 'g')) AS tsq
)
SELECT count(*) FILTER (
           WHERE to_tsvector(
               'chinese_zh',
               regexp_replace(coalesce(title, '') || ' ' || coalesce(details, ''), '([A-Za-z0-9]+)', ' \1 ', 'g')
           ) @@ q.tsq
       ) AS fts_hits,
       count(*) FILTER (WHERE title ILIKE '%H17%' OR details ILIKE '%H17%') AS substring_hits
FROM copilot, q
WHERE "delete" = FALSE;

-- 3) 确认索引可用，计划中应出现 idx_copilot_document_tsv
BEGIN;
SET LOCAL enable_seqscan = off;
EXPLAIN (COSTS OFF)
SELECT copilot_id
FROM copilot
WHERE "delete" = FALSE
  AND to_tsvector('chinese_zh', regexp_replace(coalesce(title, '') || ' ' || coalesce(details, ''), '([A-Za-z0-9]+)', ' \1 ', 'g'))
      @@ plainto_tsquery('chinese_zh', regexp_replace('H17', '([A-Za-z0-9]+)', ' \1 ', 'g'));
ROLLBACK;
```

## 4. 手工补建（仅限 V4 已在无 zhparser 环境执行过的情况）

确认已切换到支持 zhparser 的镜像并完成备份。在维护窗口，由有扩展和建索引权限的账号连接业务库，确认 `current_schema()` 与应用一致，再手动执行[完整 V4 脚本](../src/main/resources/db/migration/V4__zhparser_document_search.sql)。Flyway 不会自动重跑已记录的 V4，无需删除迁移历史。

用应用账号确认配置位于当前 schema、`indisvalid` 为真且索引表达式正确，再重启应用并执行第 3.6 节的回归检查。

```sql
SELECT current_schema(), cfgname, cfgnamespace::regnamespace FROM pg_ts_config WHERE cfgname = 'chinese_zh';

SELECT i.indisvalid, pg_get_indexdef(i.indexrelid)
FROM pg_index i
    JOIN pg_class c ON c.oid = i.indexrelid
    JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = current_schema()
  AND c.relname = 'idx_copilot_document_tsv';
```

## 5. 词典与索引维护

通过 `postgresql.conf` 或启动参数 `-c` 设置 `zhparser.extra_dicts`、`zhparser.multi_duality`、`zhparser.multi_zmain`，重启 PostgreSQL 后用 `SHOW` 核对。会话级设置可能不被并行进程继承。

修改词典或分词参数后，在同一连接中执行以下语句。并行建索引的进程可能拿不到自定义词典，导致漏检。`REINDEX CONCURRENTLY` 不能放在事务块内。

```sql
SET max_parallel_maintenance_workers = 0;
REINDEX INDEX CONCURRENTLY idx_copilot_document_tsv;
RESET max_parallel_maintenance_workers;
```

验证时在同一数据快照内比较索引和顺序扫描，避免并发写入干扰。用 `EXPLAIN` 核对实际计划；两次查询的行数和 ID 摘要应一致。可替换为 `挂机`、`ZT-EX-8` 等关键词复查。

```sql
BEGIN ISOLATION LEVEL REPEATABLE READ;
CREATE TEMP VIEW search_hits AS
SELECT copilot_id FROM copilot WHERE status='PUBLIC' AND "delete"=false
  AND to_tsvector('chinese_zh', regexp_replace(coalesce(title,'')||' '||coalesce(details,''),'([A-Za-z0-9]+)',' \1 ','g'))
      @@ plainto_tsquery('chinese_zh', regexp_replace('望','([A-Za-z0-9]+)',' \1 ','g'));

SET LOCAL enable_seqscan = off;
SELECT count(*), md5(string_agg(copilot_id::text, ',' ORDER BY copilot_id)) FROM search_hits;
SET LOCAL enable_seqscan = on;
SET LOCAL enable_bitmapscan = off;
SET LOCAL enable_indexscan = off;
SELECT count(*), md5(string_agg(copilot_id::text, ',' ORDER BY copilot_id)) FROM search_hits;
ROLLBACK;
```

## 6. 回滚

先停应用。若尚未创建 zhparser 对象，可切回原 PG18 镜像。否则在切回前核对所有业务库中的依赖，确认以下对象仅供本服务使用后再移除。若仍有其他依赖，停止回滚，不要强制级联删除。

```sql
DROP INDEX IF EXISTS idx_copilot_document_tsv;
DROP TEXT SEARCH CONFIGURATION IF EXISTS chinese_zh;
DROP EXTENSION IF EXISTS zhparser;
```

移除 zhparser 的启动参数和词典挂载，再恢复原镜像。若从第 3.2 节的备份恢复，须先处理备份后的新增数据。
