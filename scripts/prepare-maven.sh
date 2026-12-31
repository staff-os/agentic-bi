#!/usr/bin/env bash
# 预取发行包，不传入构建目标。依赖解析、静态检查与测试留给原构建步骤。
set -euo pipefail
cd "$(dirname "$0")/../backend"
tmp=$(mktemp -d)
trap 'rm -f "$tmp/log" "$tmp/wgetrc"; rmdir "$tmp"' EXIT

# 限制 wget 内部的重试，输出英文错误以区分临时故障与永久错误。
printf 'tries = 1\ntimeout = 30\n' > "$tmp/wgetrc"
for attempt in 1 2 3; do
  if WGETRC="$tmp/wgetrc" LC_ALL=C MVNW_VERBOSE=true ./mvnw --version > "$tmp/log" 2>&1; then
    cat "$tmp/log"
    exit 0
  else
    status=$?
  fi
  cat "$tmp/log" >&2
  if (( attempt == 3 )) ||
    ! grep -Eq '^(wget|curl): Failed to fetch ' "$tmp/log" ||
    ! grep -Eq 'ERROR (408|429|500|502|503|504):|returned error: (408|429|500|502|503|504)\b|Temporary failure in name resolution|Connection (timed out|reset|refused)|Read error|curl: \((6|7|18|28|52|55|56)\)' "$tmp/log"; then
    exit "$status"
  fi
  echo "Maven 发行包第 $attempt 次下载失败，退避后重试" >&2
  sleep $((attempt * 2))
done
