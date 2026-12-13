# zhparser 全文搜索迁移手册

## 1. 检索规则

PostgreSQL 18 使用 `chinese_zh` 对作业标题和详情分词，查询用 `plainto_tsquery`，所有词元均须命中，顺序不限。引号、`or` 和 `-` 不作为查询运算符。

### 1.1 词典

- [arknights.txt](../src/main/resources/arknights.txt) 每行 `词 1.0 1.0 n`，只追加、不重排。只收有助于搜索作业的干员名与绰号、关卡、职业、机制、练度、社区用语和 MAA 任务名。不收敌人、材料、剧情、技能或模组名等无关词条。
- 已能正确分词的词不重复添加。SCWS 优先匹配长词，添加 `变格凯尔希` 会使 `凯尔希` 漏检。连写导致错分时只补缺失段，例如为 `凯尔希思衡托` 补 `思衡托`。
- 更新后按第 5 节重建索引。用 `tsvector_to_array(to_tsvector('chinese_zh', 词))` 检查是否含完整词元，并对比真实语料的全文与字面命中数。中英文混排如 `D32钢` 可能拆分，需单独验证。

### 1.2 长词与双字检索

`zhparser.multi_duality=on` 保留相邻双字，使 `挂机` 能命中 `挂机流`，但不能恢复三字以上的子串。长词查询也须命中拆出的双字。

### 1.3 单字检索

`zhparser.multi_zmain=on` 使 `望` 能命中 `希望`。停用字（如 `的`、`和`）不产生词元，返回零条结果，不跳过过滤。无需开启 `multi_zall`。

### 1.4 无 zhparser 时的降级

首次搜索时应用检查当前 schema 的 `chinese_zh` 并缓存结果。缺失时记录警告，改为不区分大小写的子串匹配，`%` 和 `_` 按字面处理。降级查询无法使用 GIN 索引；补建后须重启应用。

## 2. Flyway V4

[V4](../src/main/resources/db/migration/V4__zhparser_document_search.sql) 在扩展可用时创建分词配置和 GIN 索引，清理失效或表达式不匹配的同名索引。无扩展时跳过，后来安装扩展需按第 4 节补建。

索引和查询都给 ASCII 字母数字段补空格，避免 `H17` 在 `[H17-4]` 中被拆分。索引表达式必须与 `CopilotDocumentSearch.DOCUMENT_TSV` 一致。修改表达式必须删除旧索引再建，不能只用 `REINDEX`。

## 3. 线上数据库迁移步骤

> 线上是**分开部署的多份 compose**（valkey / postgres / 应用各自独立）：本节命令默认在 **PG 所在 compose 目录**执行（服务名 `database`、数据目录 `./data/`）；应用侧启停需切到应用 compose 目录。仓库内 `docker/docker-compose.yml` 服务名为 `db`，请勿混用。

### 3.1 预检

```bash
docker exec postgres sh -c 'echo "$PGDATA $PG_VERSION"'
ls -l ./data/18/docker/PG_VERSION && cat ./data/18/docker/PG_VERSION
```

如果只存在 `./data/data/PG_VERSION`（旧布局），**不要继续**，先按官方 PG18 镜像旧数据目录说明迁移路径后再操作。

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

停止数据库，修改 compose（核心是将镜像换为 `docker.io/abcfy2/zhparser:18-alpine`、挂载 `arknights.txt`，并通过 `command` 开启三个启动参数）：

```yaml
services:
  database:
    image: docker.io/abcfy2/zhparser:18-alpine
    container_name: postgres
    restart: always
    command: ["postgres", "-c", "zhparser.extra_dicts=arknights.txt", "-c", "zhparser.multi_duality=on", "-c", "zhparser.multi_zmain=on"]
    volumes:
      - ./data/:/var/lib/postgresql/
      - ./arknights.txt:/usr/local/share/postgresql/tsearch_data/arknights.txt:ro
    environment:
      POSTGRES_PASSWORD: ...
    ports:
      - 5432:5432
```

执行切换并确认日志出现 `Skipping initialization`：

```bash
docker compose stop database && docker compose pull database && docker compose up -d database
```

### 3.5 启动应用，执行 Flyway

确认 PG 就绪（`docker compose exec -T database pg_isready -U postgres`）后启动应用；若应用账号无扩展权限，先由超级用户执行 `CREATE EXTENSION IF NOT EXISTS zhparser;`。

> 若本地库曾运行未发布的拆分版迁移，先核对迁移历史和索引定义。仅执行 `flyway repair` 不会重建索引。

### 3.6 验证与检索回归

```sql
-- 1) 参数、词典与映射校验
SHOW zhparser.multi_duality;
SHOW zhparser.multi_zmain;
SELECT to_tsvector('chinese_zh', '挂机流');  -- 应同时含 '挂机流' 与 '挂机'
SELECT to_tsvector('chinese_zh', '希望');    -- 应含单字 '望'
SELECT * FROM ts_debug('chinese_zh', '阿米娅 危机合约 挂机流');
SELECT plainto_tsquery('chinese_zh', '精二');       -- 应为 '精' & '二'
SELECT plainto_tsquery('chinese_zh', '阿米娅挂机'); -- 应为 '阿米娅' & '挂机'

SELECT t.alias, m.maptokentype
FROM pg_ts_config_map m
JOIN pg_ts_config c ON c.oid = m.mapcfg
JOIN pg_ts_parser p ON p.prsname = 'zhparser'
JOIN LATERAL ts_token_type(p.oid) t ON t.tokid = m.maptokentype
WHERE c.cfgname = 'chinese_zh'
ORDER BY t.alias; -- 应包含 a,d,e,i,l,m,n,r,t,v

-- 2) 关卡号 / 字母数字归一化回归（把 H17 换成 IW-EX-1 / S3 / CE-5 / 1-7 再跑一次；fts_hits 为 0 说明归一化未生效）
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

-- 3) 确认命中表达式 GIN 索引（应看到 Bitmap Index Scan on idx_copilot_document_tsv）
SET enable_seqscan = off;
EXPLAIN (COSTS OFF)
SELECT copilot_id
FROM copilot
WHERE "delete" = FALSE
  AND to_tsvector('chinese_zh', regexp_replace(coalesce(title, '') || ' ' || coalesce(details, ''), '([A-Za-z0-9]+)', ' \1 ', 'g'))
      @@ plainto_tsquery('chinese_zh', regexp_replace('H17', '([A-Za-z0-9]+)', ' \1 ', 'g'));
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

- **参数必须走启动配置**：`zhparser.extra_dicts`、`zhparser.multi_duality`、`zhparser.multi_zmain` 必须通过服务端启动参数（`-c`）或 `postgresql.conf` 指定并重启 PG 生效；**不要用会话级 `SET` 验证或变更**，并行 worker 会忽略会话设置并按另一套口径切词，导致同一查询在并行/非并行计划下命中不一致。
- **重建索引必须关闭并行**：修改词典或 `multi_duality` / `multi_zmain` 开关后，先用 `SHOW` 确认新参数已生效，再关闭并行执行 `REINDEX`（并行 maintenance worker 拿不到 `extra_dicts`，会静默漏写词典词元 posting）：

```sql
SET max_parallel_maintenance_workers = 0;
REINDEX INDEX CONCURRENTLY idx_copilot_document_tsv;
```

- **重建后一致性自检**：分别在 `enable_seqscan = off`（强制走索引）和 `on`（允许顺序扫描）下对比命中行数与行集合哈希，两者 `n` 与 `h` 必须逐字一致（可把 `'望'` 替换为 `'挂机'`、`'ZT-EX-8'` 等多字或关卡号关键词再测）：

```bash
podman exec -i postgres psql -U postgres -d zoot -X -A -F'|' -f - <<'SQL'
SET enable_seqscan = off;
SELECT count(*) AS n, md5(string_agg(copilot_id::text, ',' ORDER BY copilot_id)) AS h
FROM copilot WHERE status='PUBLIC' AND "delete"=false
  AND to_tsvector('chinese_zh', regexp_replace(coalesce(title,'')||' '||coalesce(details,''),'([A-Za-z0-9]+)',' \1 ','g'))
      @@ plainto_tsquery('chinese_zh', regexp_replace('望','([A-Za-z0-9]+)',' \1 ','g'));
SET enable_seqscan = on;
SELECT count(*) AS n, md5(string_agg(copilot_id::text, ',' ORDER BY copilot_id)) AS h
FROM copilot WHERE status='PUBLIC' AND "delete"=false
  AND to_tsvector('chinese_zh', regexp_replace(coalesce(title,'')||' '||coalesce(details,''),'([A-Za-z0-9]+)',' \1 ','g'))
      @@ plainto_tsquery('chinese_zh', regexp_replace('望','([A-Za-z0-9]+)',' \1 ','g'));
SQL
```

## 6. 回滚

- **仅切换镜像、尚未启动新版应用**：将 compose 中 PG 镜像改回 `postgres:18-alpine` 启动即可（PG18 同大版本数据目录兼容）。
- **已创建扩展和索引**：先停应用，执行以下 SQL 后再切回官方镜像（或直接用 3.2 的 `./data` 备份恢复）：

```sql
DROP INDEX IF EXISTS idx_copilot_document_tsv;
DROP TEXT SEARCH CONFIGURATION IF EXISTS chinese_zh;
DROP EXTENSION IF EXISTS zhparser CASCADE;
```

## 7. 风险与注意事项

1. **`CREATE INDEX` 会锁写并消耗磁盘**：`copilot` 数据量较大时，建议在维护窗口由 DBA 预先关闭并行并执行 `CREATE INDEX CONCURRENTLY idx_copilot_document_tsv ...`，V4 中的 `IF NOT EXISTS` 会自动跳过。
2. **生产镜像建议固定 digest 或自行构建**：`abcfy2/zhparser:18-alpine` 为浮动 tag，每周跟随上游重建。
