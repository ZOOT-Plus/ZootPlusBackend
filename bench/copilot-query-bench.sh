#!/usr/bin/env bash
# 用法：./bench/copilot-query-bench.sh [run-label]，每次对比使用不同的标签。
# BASE_URL 指定目标服务；CONCURRENCY 控制并发，WARMUP 和 LIMIT 分别控制预热请求数和每页条数。
# bench/results/<run-label>/ 下保存 oha 原始 JSON 和 summary.tsv。
set -euo pipefail

BENCH_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENDPOINT="${BASE_URL:-http://127.0.0.1:8848}/copilot/query"
CONCURRENCY="${CONCURRENCY:-1}"
WARMUP="${WARMUP:-10}"
LIMIT="${LIMIT:-10}"
LABEL="${1:-$(date +%Y%m%d-%H%M%S)}"
OUT_DIR="$BENCH_DIR/results/$LABEL"

for bin in oha jq curl; do command -v "$bin" >/dev/null || { echo "缺少依赖: $bin" >&2; exit 1; }; done

# 名称|document|page|请求数|基线 total|说明
# 基线来自固定数据集（42075 份公开作业，zhparser 开启 multi_duality 和 multi_zmain）。
# 数据或词典不同也会导致 MISMATCH。括号内的 LIKE 命中数仅供比较分词差异。
CASES=(
    "挂机-高频词|挂机|1|60|12646|高频词（LIKE 子串 12648）"
    "作业-高频词|作业|1|60|11084|高频词 ~11.1k（LIKE 11294，单字切分漏召）"
    "突袭-高频词|突袭|1|60|7207|高频词 ~7.2k（LIKE 7222）"
    "模组-高频词|模组|1|60|6684|高频词 ~6.7k（LIKE 6684）"
    "单核-中频词|单核|1|80|3818|中高频 ~3.8k（LIKE 3819）"
    "低配-中频词|低配|1|80|2519|中频 ~2.5k（LIKE 2749）"
    "磨难-中频词|磨难|1|80|2328|中频 ~2.3k"
    "标准-中频词|标准|1|100|1276|中频 ~1.3k"
    "银灰-低频词|银灰|1|100|635|低频 ~0.6k"
    "逻各斯-低频词|逻各斯|1|120|394|示例关键词 ~0.4k"
    "史尔特尔-低频词|史尔特尔|1|120|98|低频 ~100"
    "锡兰-极低频词|锡兰|1|150|5|极少命中"
    "蜘蛛侠-无命中|蜘蛛侠|1|150|0|分词后无命中"
    "单核 挂机-双词|单核 挂机|1|100|862|分词后双词交集"
    "低配 突袭-双词|低配 突袭|1|120|222|双词交集"
    "逻各斯 模组-双词|逻各斯 模组|1|120|129|双词交集"
    "银灰 单核-双词|银灰 单核|1|120|27|双词交集"
    "ZT-EX-8-关卡号|ZT-EX-8|1|120|55|英文数字关键词"
    "令-单字-词典词条|令|1|80|1226|multi_zmain：单字与 LIKE 一致（LIKE 1226）"
    "望-单字-非词典|望|1|80|1035|multi_zmain 补单字词元后才召回（旧口径 993/1401，LIKE 1035）"
    "陈-单字-被长词吞掉|陈|1|80|281|multi_zmain：与 LIKE 一致（LIKE 281）"
    "无关键词基线||4|80|42075|空关键词 page=4 绕开 Redis 首页缓存"
)

mkdir -p "$OUT_DIR"
SUMMARY="$OUT_DIR/summary.tsv"
printf 'case\tdocument\tpage\tn\texpected_total\tactual_total\tp50_ms\tp90_ms\tp99_ms\trps\tsuccess_rate\tnote\n' > "$SUMMARY"

printf '== Copilot 搜索基准 ==\ntarget      : %s\nlabel       : %s\nconcurrency : %s (oha -c)\n' "$ENDPOINT" "$LABEL" "$CONCURRENCY"
printf 'warmup/case : %s\noutput      : %s\n\n' "$WARMUP" "$OUT_DIR"

# 服务可用性检查：page=4 避免写 Redis 首页缓存
curl -sf -o /dev/null "$ENDPOINT?page=4&limit=1&desc=true&orderBy=hot" || { echo "服务不可用: $ENDPOINT" >&2; exit 1; }

idx=0
for case in "${CASES[@]}"; do
    idx=$((idx + 1))
    IFS='|' read -r name doc page n expected note <<<"$case"

    url="$ENDPOINT?page=$page&limit=$LIMIT&desc=true&orderBy=hot${doc:+&document=$(jq -rn --arg v "$doc" '$v|@uri')}"
    slug=$(printf '%02d-%s' "$idx" "${name// /_}")

    actual=$(curl -s "$url" | jq -r '.data.total // "ERR"')
    [[ "$actual" == "$expected" ]] && flag=ok || flag=MISMATCH

    oha -n "$WARMUP" -c "$CONCURRENCY" --no-tui --output-format quiet "$url" >/dev/null 2>&1 || true

    json_file="$OUT_DIR/$slug.json"
    p50=-1 p90=-1 p99=-1 rps=-1 ok=0
    # 全部请求失败时 oha 仍可能退出 0，此时百分位为 null。
    if oha -n "$n" -c "$CONCURRENCY" --no-tui --output-format json "$url" >"$json_file" 2>"$OUT_DIR/$slug.err" &&
        metrics=$(jq -r '.latencyPercentiles as $l | [($l.p50*1000|round),($l.p90*1000|round),($l.p99*1000|round),
                     ((.summary.requestsPerSec*100|round)/100),.summary.successRate] | @tsv' "$json_file" 2>>"$OUT_DIR/$slug.err"); then
        read -r p50 p90 p99 rps ok <<<"$metrics"
        printf '[%02d/%02d] %-14s total=%-6s(%-8s) p50=%4sms p90=%4sms p99=%4sms rps=%-6s ok=%s\n' \
            "$idx" "${#CASES[@]}" "$name" "$actual" "$flag" "$p50" "$p90" "$p99" "$rps" "$ok"
    else
        echo "[$idx/${#CASES[@]}] $name: 测量失败，见 $slug.err" >&2
    fi
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
        "$name" "$doc" "$page" "$n" "$expected" "$actual" "$p50" "$p90" "$p99" "$rps" "$ok" "$note" >>"$SUMMARY"
done

echo
echo "== summary =="
column -t -s $'\t' "$SUMMARY" 2>/dev/null || cat "$SUMMARY"
echo
echo "结果目录: $OUT_DIR"
