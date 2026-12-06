# zhparser 全文搜索迁移手册

本文档说明作业搜索的全文检索方案：PostgreSQL 18 + zhparser 直接对 `copilot.title` / `copilot.details`
建表达式 GIN 索引，应用侧用 `plainto_tsquery('chinese_zh', ...)` 查询，不需要应用内分词与倒排索引。

## 1. 目标架构

- PG 镜像：`abcfy2/zhparser:18-alpine`（数据目录 `/var/lib/postgresql/18/docker`）
- 文本搜索配置：`chinese_zh`（parser = zhparser，复用镜像默认配置，不存在时由 V4 创建）
- 领域词典：`arknights.txt`，每行格式 `词 1.0 1.0 n`
- 检索口径：`zhparser.multi_duality=on`（长词子串召回，见 1.2）
- 单字检索：`zhparser.multi_zmain=on`（单字召回与 LIKE 子串一致，见 1.3）
- 索引：`copilot.title` + `copilot.details` 经 ASCII 归一化后的表达式 GIN 索引
- 查询：`plainto_tsquery`，分词后所有词按 AND 匹配（任意位置、与顺序无关）；
  输入中的 `or` / `-` / 引号等**不会**被解释成运算符，而是当作普通文本分词

### 1.1 词典词条维护规则

- **收录范围**：只收能提升 `copilot.title` / `copilot.details` 检索的词汇 —— ① 干员名、干员绰号 ② 关卡名（含活动关、集成战略关卡/区域、危机合约赛季与行动地点）③ 职业与分支 ④ 作战机制与属性术语 ⑤ 社区黑话与练度术语（单核 / 满潜 / 专三 / 好抄 …）⑥ MAA 任务名与站内界面用词。
- **不收录**（与作业战斗检索无关）：敌人/怪兽名、道具材料与家具、勋章、基建技能与房间、寻访名、模组名、技能名、肉鸽收藏品/结局/分队、世界观与种族（国家/种族/阵营/势力）、NPC。
- **收录判据**：该词在 `plainto_tsquery('chinese_zh', 词)` 下必须成为**单个词元**；已收录或本就能切成单词元的不重复收录（如 `单核` 曾被切成空词元、`练度` 被切成 `练`，这类词会造成漏召回或大量误召回）。
- **不要收录与已收录词子串重叠的长词**：SCWS 按最长匹配切分，加入长词 X 会让含 X 的文档不再命中其 3 字及以上子串 Y 的查询（2 字子串由 `multi_duality` 救回，单字由 `multi_zmain` 救回；`pg_settings` 里 zhparser 的 8 个 GUC 均无法改变固定的 2 字二元组窗口）。例如存在 `变格凯尔希` 时，搜 `凯尔希` 会漏召回。若拆开分词时检索已经准确，就不要加长词。
- **无分隔拼接的漏召回**：例如「凯尔希·思衡托」无分隔连写成 `凯尔希思衡托` 时，目标词可能被切碎导致漏召回；应补缺失段 `思衡托` 使切分恢复为 `凯尔希 思衡托`，而非把整串长词加入词典。
- **格式与校验**：词条只追加、不重排。改词典后需在挂载新词典的实例上逐条验证词条出现在 `tsvector_to_array(to_tsvector('chinese_zh', 词))` 中（不能直接比 `::text`，因 `multi_duality` / `multi_zmain` 会额外产出二元组与单字），并用真实语料对比 `plainto_tsquery` 与字面命中数。已知例外是 `D32钢` 这类 ASCII 与中文混排词——它固定切成 `32` + `d32` + `钢`，靠查询侧给 ASCII 段补空格仍能命中，留着无害。词典生效与索引重建见第 5 节。

### 1.2 检索口径：长词吞短词与 `multi_duality`

词典里的长词会吞掉子串（如收录 `挂机流` 后，查询 `挂机` 命不中只含 `挂机流` 的文档）。开启 `zhparser.multi_duality=on` 后，索引同时保留长词元与相邻二元组：

```sql
SELECT to_tsvector('chinese_zh', '摆完挂机 挂机流 凛御银灰 低配单核 银灰专三');
-- '摆完挂机' '摆完' '完挂' '挂机' '挂机流' '凛御银灰' '御银' '银灰' '低配' '单核' '专三'
```

代价与约束：

- 索引平均词元数 +20%；
- 4 字以上查询同样拆成「长词 AND 各二元组」（`plainto_tsquery('chinese_zh','摆完挂机')` = `'摆完挂机' & '摆完' & '完挂' & '挂机'`），2 字查询不受影响；它救不回 3 字以上子串的漏召回（见 1.1）。

### 1.3 单字检索与 `multi_zmain`

SCWS 只在「单字被单独切出来」时才产生单字词元，开启 `zhparser.multi_zmain=on` 后，单字词元覆盖范围与 LIKE 子串一致（词典里只保留少数单字词条：`陈 山 年 空 梅 拐 令 夕 孑 轴`）：

```sql
SELECT to_tsvector('chinese_zh', '希望');        -- '希':2 '希望':1 '望':3
SELECT to_tsvector('chinese_zh', '军用望远镜');  -- '军':1 '望':6 '望远':4 '望远镜':3 '用':2 '远镜':5 '镜':7
```

代价与约束：

- 索引平均词元数 +23%（`multi_zall` 会再多 +47% 且无额外收益，不要开启）；
- 多字查询不受影响；
- **停用字仍搜不到**：`plainto_tsquery('chinese_zh', '的')` / `('和')` 是空查询（`contains only stop words`），返回 0 行。

> **单字符、切不出词元的查询走 FTS 是有意为之**：旧实现（`dev` 的 `SegmentService`）对 `keyword.length == 1 && isLetterOrDigit`（含单个汉字）跳过文档过滤并返回全部可见作业。现统一交给 FTS，普通汉字靠 `multi_zmain` 覆盖，停用字返回 0 行而非全量；该行为由 `CopilotRepositoryTest` 固定，不要恢复「单字符跳过文档过滤」。

### 1.4 无 zhparser 环境的降级

本地开发、官方 `postgres` 镜像、以及 V4 被跳过的库都没有 `chinese_zh` 配置。此时检索不报错，而是降级为 `title`/`details` 的 LIKE 子串匹配（见 `CopilotDocumentSearch.FALLBACK_CONDITION` 与 `CopilotRepository`）：

- **探测与缓存**：首次文档检索时查询 `pg_ts_config`（按 `current_schema()` 判定），结果缓存在 repository 实例上；补建 zhparser 后需重启应用才会切回 FTS。
- **语义差异**：子串匹配而非分词 AND、不区分大小写、`%`/`_` 按字面匹配（转义符用 `!`，避开 Jdbi 词法器把 `\'` 当转义引号导致吞掉后续 `?` 占位符的问题）。
- **性能**：降级路径无法使用 GIN 索引，大表上是顺序扫描，仅适合开发/测试环境；降级时应用会输出 warn 日志。

## 2. Flyway V4 兜底逻辑

`V4__zhparser_document_search.sql` 按以下顺序幂等执行：

1. 当 `pg_available_extensions` 存在 `zhparser` 时执行 `CREATE EXTENSION IF NOT EXISTS zhparser`（无扩展环境自动跳过；若应用数据库账号没有 `CREATE EXTENSION` 权限会显式失败，需先由超级用户建扩展）。
2. 扩展存在时创建 `chinese_zh`，并映射 token 类型 `n, v, a, i, e, l, t, d, r, m`（相对镜像默认补上 `d` 副词、`r` 代词、`m` 数词，避免「精二」丢掉「二」；助词/标点/介词/连词等不映射）。
3. 关闭维护并行（`max_parallel_maintenance_workers = 0`），清理失效或表达式不匹配的同名旧索引后创建 `idx_copilot_document_tsv`（表达式与 `CopilotDocumentSearch.DOCUMENT_TSV` 必须逐字一致）。

> **ASCII / 关卡号归一化**：SCWS 切词受上下文影响——裸 `H17` 切成 `h17`，而 `[H17-4]` 切成 `h` + `17` + `4`，`S3磨难` 里紧邻中文的 ASCII 段甚至会被丢弃。因此文档与查询侧统一用 `regexp_replace(..., '([A-Za-z0-9]+)', ' \1 ', 'g')` 给 ASCII 字母数字补空格。
>
> **改配置 vs 改表达式**：调整词典、GUC 参数或词性映射后需 `REINDEX`（见第 5 节）；若改动索引表达式（例如归一化正则），`REINDEX` 不够，必须删掉旧索引重建，否则规划器不会使用该索引。
>
> **环境补建**：若库已在无 zhparser 环境跑过 V4，后续切到 zhparser 镜像时需按第 4 节手工补建。线上正式迁移应在**切换 PG 镜像之后、首次启动新版应用之前**完成环境准备。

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
docker compose start database
```

### 3.3 数据副本 dry-run

```bash
sudo cp -a ./data ./data-dryrun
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

> 若测试/本地库曾执行过更早版本的未发布迁移（如 `V3__zhparser_document_search.sql`、`V4__zhparser_level_code_tokenization.sql` 或早期校验和不同的 `V4__zhparser_document_search.sql`），不要只跑 `flyway repair`（不会重建索引），应从 `flyway_schema_history` 删除对应旧 `script` 记录后重启应用让 V4 重新执行。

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

由超级用户在**应用 `search_path` 的首个 schema**（默认 `public`）下执行，完成后**重启应用实例**以刷新可用性探测缓存：

```sql
CREATE EXTENSION IF NOT EXISTS zhparser;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_ts_config
        WHERE cfgname = 'chinese_zh'
          AND cfgnamespace = current_schema()::regnamespace
    ) THEN
        CREATE TEXT SEARCH CONFIGURATION chinese_zh (PARSER = zhparser);
    END IF;
END
$$;

ALTER TEXT SEARCH CONFIGURATION chinese_zh
    DROP MAPPING IF EXISTS FOR n, v, a, i, e, l, t, d, r, m;
ALTER TEXT SEARCH CONFIGURATION chinese_zh
    ADD MAPPING FOR n, v, a, i, e, l, t, d, r, m WITH simple;

SET max_parallel_maintenance_workers = 0;

CREATE INDEX IF NOT EXISTS idx_copilot_document_tsv
    ON copilot
    USING gin (
        to_tsvector(
            'chinese_zh',
            regexp_replace(
                coalesce(title, '') || ' ' || coalesce(details, ''),
                '([A-Za-z0-9]+)',
                ' \1 ',
                'g'
            )
        )
    );
```

补建后用**应用账号**自检配置与索引有效性（`indisvalid` 为 false 时先 `DROP INDEX idx_copilot_document_tsv;` 再重建）：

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
