-- 安全的 zhparser 兜底初始化：
-- 1. 仅当镜像/服务器提供 zhparser 扩展时才创建扩展；
-- 2. 扩展不存在（如官方 postgres 镜像、embedded PG 测试环境）时整段跳过，不影响其他迁移；
-- 3. 应用连接的数据库账号若无 CREATE EXTENSION 权限，这里会显式失败，避免带病启动。
--
-- 版本号：本文件曾编为 V3，与 dev 已发布的 V3__add_recommendation_snapshot.sql 版本号冲突
-- （Flyway 对同版本号直接拒绝启动），故改为 V4；原本单独的 V4__zhparser_level_code_tokenization.sql
-- （关卡号归一化索引，未发布）已并入本文件末尾。
-- 本地库若应用过拆分前的 zhparser 迁移，需先按 script 名删掉 flyway_schema_history 里对应行，
-- 下次启动时 Flyway 会补应用 V4（幂等，含删旧索引重建），详见 docs/zhparser-migration.md 第 3 节。

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'zhparser') THEN
        EXECUTE 'CREATE EXTENSION IF NOT EXISTS zhparser';
    END IF;
END
$$;

-- 复用 abcfy2/zhparser 镜像自带的 chinese_zh 配置；已有库 init 脚本不会执行，
-- 所以这里做一次幂等创建。
-- 映射集合在镜像默认的 a/e/i/l/n/t/v 之外补上 d(副词)/r(代词)/m(数词)：
-- zhparser 共声明 26 种 token type，未映射的类型会被 to_tsvector 静默丢弃，
-- 而作业标题/描述里「非常」「这个」「二」这类成分很常见——尤其 m，
-- 缺了它「精二」只会剩下「精」。
-- 领域词库 arknights.txt 的词性已统一为 n，所以自定义词不依赖 x；
-- 助词(u)/标点(w)/介词(p)/连词(c) 等纯功能词保持不映射，避免无意义词元进入索引。
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'zhparser') THEN
        IF NOT EXISTS (
            SELECT 1
            FROM pg_ts_config
            WHERE cfgname = 'chinese_zh'
              AND cfgnamespace = current_schema()::regnamespace
        ) THEN
            CREATE TEXT SEARCH CONFIGURATION chinese_zh (PARSER = zhparser);
        END IF;

        ALTER TEXT SEARCH CONFIGURATION chinese_zh
            DROP MAPPING IF EXISTS FOR n, v, a, i, e, l, t, d, r, m;

        ALTER TEXT SEARCH CONFIGURATION chinese_zh
            ADD MAPPING FOR n, v, a, i, e, l, t, d, r, m WITH simple;
    END IF;
END
$$;

-- 对 title/details 的 zhparser 表达式建 GIN 索引，表达式含「ASCII 段补空格」归一化。
-- 查询条件必须与这里的表达式完全一致（见 CopilotDocumentSearch.DOCUMENT_TSV）。
--
-- 归一化：给每段 ASCII 字母数字两侧补空格，让 `H17` / `S3` / `IW-EX-1` 这类关卡号无论前后
-- 是中文、括号还是连字符都切成同一个词元（见 CopilotDocumentSearch.ASCII_RUN_PAD）。
-- 起因：SCWS 的切词随上下文漂移——裸 'H17' 切成 'h17'，而 '[H17-4]' 切成 'h' + '17' + '4'，
-- 两者永不相等，于是「搜 H17」匹配不到标题 '[H17-4]'；'S3磨难' 里紧邻中文的 ASCII 段
-- 甚至会被整段丢弃。
--
-- 建索引前必须关掉并行 maintenance worker：zhparser 的 extra_dicts 在并行 worker 里不生效
--   （WARNING: parameter "zhparser.extra_dicts" cannot be set during a parallel operation），
-- 索引会按「无自定义词典」的口径切词，与查询时的口径不一致 → 词典长词（单核/阿米娅）漏 posting，
-- 表现为「一部分能搜到、另一部分静默漏召回」。
--
-- 表达式变化后 REINDEX 不够：查询条件与索引表达式不匹配时规划器不会使用该索引，
-- 搜索会退化为全表顺序扫描，所以表达式不符的同名索引要先删掉再重建。
-- DBA 按新表达式预建（CREATE INDEX CONCURRENTLY）的索引会被保留；但被中断的并发建索引
-- 会留下 indisvalid = false 的同名索引，IF NOT EXISTS 同样跳过它 → 索引永远不可用。
DO $$
DECLARE
    index_def text;
    index_valid boolean;
BEGIN
    IF EXISTS (
        SELECT 1
        FROM pg_ts_config
        WHERE cfgname = 'chinese_zh'
          AND cfgnamespace = current_schema()::regnamespace
    ) THEN
        SELECT pg_get_indexdef(i.indexrelid), i.indisvalid
        INTO index_def, index_valid
        FROM pg_index i
            JOIN pg_class c ON c.oid = i.indexrelid
            JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = current_schema()
          AND c.relname = 'idx_copilot_document_tsv';

        -- pg_get_indexdef 会把字面量渲染成 '...'::text，逐字比对整段定义会随 PG 版本漂移，
        -- 所以比对表达式的区分特征：索引方法、配置名、归一化正则、被检索的两列。
        IF FOUND AND (
            NOT index_valid
            OR index_def NOT LIKE '%USING gin%'
            OR index_def NOT LIKE '%chinese_zh%'
            OR index_def NOT LIKE '%regexp_replace%'
            OR index_def NOT LIKE '%([A-Za-z0-9]+)%'
            OR index_def NOT LIKE '%title%'
            OR index_def NOT LIKE '%details%'
        ) THEN
            DROP INDEX idx_copilot_document_tsv;
        END IF;

        PERFORM set_config('max_parallel_maintenance_workers', '0', true);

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
    END IF;
END
$$;
