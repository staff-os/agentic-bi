#!/usr/bin/env bash
# 在测试机执行：release.sh deploy <40 位提交号> | rollback | status
# 退出码：0 成功，1 出错，3 目标版本未通过验收且已恢复原版本，4 未通过且没有可恢复的版本。
set -euo pipefail
umask 077
controller=$(cd "$(dirname "$0")" && pwd -P)
root=$(cd "$controller/../.." && pwd -P)
command=${1:-status}
mkdir -p "$root/backups" "$root/failures" "$root/checks"
exec 9>>"$root/lock"
flock -w 900 9 || { echo "另一次部署仍在进行" >&2; exit 1; }

read_state() { cat "$root/$1" 2>/dev/null || true; }
say() { echo "[测试环境] $*"; }
write_state() {
  printf '%s\n' "$2" > "$root/$1.tmp" && mv "$root/$1.tmp" "$root/$1"
}

project() {
  local name
  name=$(sed -n 's/^BI_TEST_PROJECT=//p' "$root/env")
  [ -n "$name" ] || { echo "$root/env 缺少 BI_TEST_PROJECT" >&2; return 1; }
  echo "$name"
}

dc() {
  local sha=$1 project
  project=$(project) || return 1
  shift
  BI_TEST_SHA=$sha docker compose -p "$project" --env-file "$root/env" -f "$root/releases/$sha/docker-compose.yml" "$@"
}

init_env() {
  # 密钥只在测试机生成和保存，不经过开发机，也不输出。
  secret() { openssl rand -hex 24; }
  if [ -f "$root/env" ]; then
    if ! grep -q '^BI_TEST_ANALYST_PASSWORD=' "$root/env"; then
      cp "$root/env" "$root/env.tmp"
      echo "BI_TEST_ANALYST_PASSWORD=Bi3-$(secret)" >> "$root/env.tmp"
      mv "$root/env.tmp" "$root/env"
    fi
    return
  fi
  {
    # 按完整路径区分，不同上级目录下的同名目录不会共用容器和数据库。
    echo "BI_TEST_PROJECT=$(basename "$root")-$(printf %s "$root" | sha256sum | cut -c1-10)"
    echo "BI_DB_PASSWORD=$(secret)"
    echo "BI_JWT_SECRET=$(secret)"
    echo "BI_DATASOURCE_SECRET_KEY=$(openssl rand -base64 32)"
    echo "BI_AUTH_BOOTSTRAP_PASSWORD=Bi1-$(secret)"
    echo "BI_TEST_PASSWORD=Bi2-$(secret)"
    echo "BI_TEST_ANALYST_PASSWORD=Bi3-$(secret)"
    echo "BI_TEST_LISTEN=${BI_TEST_LISTEN:-127.0.0.1}"
    echo "BI_TEST_PORT=${BI_TEST_PORT:-8092}"
  } > "$root/env.tmp"
  mv "$root/env.tmp" "$root/env"
}

migrations() {
  dc "$1" exec -T bi-meta psql -U bi -d bi -Atc \
    'select installed_rank, version, description, script, checksum from flyway_schema_history where success order by installed_rank' < /dev/null
}

# 旧版只保存迁移数。按 PostgreSQL COPY 格式比较备份中的完整记录，保留空值和转义。
legacy_migrations() {
  dc "$1" exec -T bi-meta pg_restore --data-only --schema=public --table=flyway_schema_history --file=- < "$2" |
    awk -F '\t' -v count="$3" '
      /^COPY public\.flyway_schema_history \(installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success\) FROM stdin;$/ {
        reading = 1; next
      }
      reading && $0 == "\\." { reading = 0; complete = 1; next }
      reading {
        if (NF != 10) bad = 1
        if ($10 == "t") { print $1 "\t" $2 "\t" $3 "\t" $5 "\t" $6; rows++ }
      }
      END { if (!complete || bad || rows + 0 != count) exit 1 }
    ' | LC_ALL=C sort -n -k1,1
}

backup() {
  dc "$1" exec -T bi-meta pg_dump -U bi -d bi -Fc < /dev/null > "$2.tmp"
  # 备份必须能读出目录，否则不继续升级。
  dc "$1" exec -T bi-meta pg_restore -l < "$2.tmp" > /dev/null
  mv "$2.tmp" "$2"
}

restore() {
  say "恢复数据库"
  dc "$1" stop bi-web bi-api < /dev/null || return 1
  dc "$1" exec -T bi-meta dropdb -U bi --force --maintenance-db=postgres bi < /dev/null || return 1
  dc "$1" exec -T bi-meta createdb -U bi --maintenance-db=postgres bi < /dev/null || return 1
  dc "$1" exec -T bi-meta pg_restore -U bi -d bi --exit-on-error < "$2"
}

# 恢复点同时保存版本和数据，旧版重新通过业务验收前不删除。
mark_pending() {
  printf '%s\n' "$1" "$2" "$(read_state previous)" "$(read_state previous-dump)" > "$root/pending.tmp"
  mv "$root/pending.tmp" "$root/pending"
}

recover() {
  [ -s "$root/pending" ] || return 0
  local old dump
  local -a pending
  mapfile -t pending < "$root/pending"
  # 兼容旧脚本只记录备份路径的恢复点。
  if [ "${#pending[@]}" -eq 1 ]; then
    old=$1
    dump=${pending[0]}
  else
    old=${pending[0]}
    dump=${pending[1]}
  fi
  [[ $old =~ ^[0-9a-f]{40}$ && $dump == "$root/backups/"* && -s $dump ]] || return 1
  say "恢复版本 $old 及操作前的数据库"
  dc "$old" up -d --wait --wait-timeout 60 bi-meta < /dev/null || return 1
  restore "$old" "$dump" || return 1
  start "$old" || { say "原版本业务验收未恢复，保留恢复点" >&2; return 1; }
  write_state current "$old" || return 1
  if [ "${#pending[@]}" -gt 1 ]; then
    write_state previous "${pending[2]}" && write_state previous-dump "${pending[3]}" || return 1
  fi
  rm -f "$root/pending" || return 1
  echo "$(date -Is) recover $old ok" >> "$root/history"
}

start() {
  local sha=$1 part container expected running revision index_sha report
  local project
  project=$(project) || return 1
  dc "$sha" up -d --wait --wait-timeout 180 < /dev/null || return 1
  report="$root/checks/$(date +%Y%m%d%H%M%S%N)-$sha.log"
  for part in api web; do
    expected=$(docker image inspect --format '{{.Id}}' "ghcr.io/staff-os/agentic-bi-$part:$project-$sha") || return 1
    container=$(dc "$sha" ps -q "bi-$part") || return 1
    running=$(docker inspect --format '{{.Image}}' "$container") || return 1
    revision=$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$running") || return 1
    if [[ ! $expected =~ ^sha256:[0-9a-f]{64}$ || $expected != "$running" || $revision != "$sha" ]]; then
      say "运行中的 $part 镜像与目标版本不一致" | tee -a "$report" >&2
      return 1
    fi
    say "$sha $part $running" | tee -a "$report" || return 1
  done
  index_sha=$(dc "$sha" exec -T bi-web sha256sum /usr/share/nginx/html/index.html < /dev/null) || return 1
  [[ ${index_sha%% *} =~ ^[0-9a-f]{64}$ ]] || return 1
  BI_TEST_SHA=$sha python3 "$controller/smoke.py" "$root/env" "${index_sha%% *}" "$report" 2>&1 | tee -a "$report"
}

deploy() {
  local sha=$1 current dump image project revision
  [[ $sha =~ ^[0-9a-f]{40}$ ]] || { echo "需要完整提交号" >&2; exit 1; }
  for image in api web; do
    revision=$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' \
      "ghcr.io/staff-os/agentic-bi-$image:sha-$sha") || { echo "测试机缺少 $image 镜像" >&2; exit 1; }
    [ "$revision" = "$sha" ] || { echo "$image 镜像提交与目标不一致" >&2; exit 1; }
  done
  init_env
  project=$(project)
  # 每套环境用自己的标签引用镜像，其他环境清理旧版本时不会影响这里的运行和回滚。
  for image in api web; do
    docker image tag "ghcr.io/staff-os/agentic-bi-$image:sha-$sha" "ghcr.io/staff-os/agentic-bi-$image:$project-$sha"
  done
  current=$(read_state current)
  dump=""
  if [ -n "$current" ]; then
    recover "$current"
    current=$(read_state current)
    dc "$current" up -d --wait --wait-timeout 60 bi-meta < /dev/null
    dump="$root/backups/$(date +%Y%m%d%H%M%S%N)-before-${sha:0:12}.dump"
    say "备份数据库"
    backup "$current" "$dump"
    migrations "$current" > "$dump.migrations"
    mark_pending "$current" "$dump"
  fi
  say "启动 $sha"
  if start "$sha"; then
    if [ -n "$current" ] && [ "$current" != "$sha" ]; then
      write_state previous "$current"
      write_state previous-dump "$dump"
    fi
    write_state current "$sha"
    rm -f "$root/pending"
    echo "$(date -Is) deploy $sha ok" >> "$root/history"
    prune
    say "部署完成 $sha"
    return
  fi
  dc "$sha" logs --no-color --tail 400 > "$root/failures/$sha.log" 2>&1 < /dev/null || true
  echo "$(date -Is) deploy $sha failed" >> "$root/history"
  say "新版本没有通过验收，日志在 $root/failures/$sha.log" >&2
  if [ -z "$current" ]; then
    dc "$sha" stop < /dev/null
    exit 4
  fi
  recover "$current" || exit 1
  say "已恢复 $current" >&2
  exit 3
}

rollback() {
  local current previous dump safety now before
  current=$(read_state current)
  [ -n "$current" ] || { echo "还没有通过验收的版本" >&2; exit 1; }
  init_env
  recover "$current"
  current=$(read_state current)
  previous=$(read_state previous)
  dump=$(read_state previous-dump)
  [ -n "$previous" ] || { echo "没有可以回滚的版本" >&2; exit 1; }
  [ -s "$dump" ] || { echo "找不到升级前的备份 $dump" >&2; exit 1; }
  safety="$root/backups/$(date +%Y%m%d%H%M%S%N)-rollback-${current:0:12}.dump"
  backup "$current" "$safety"
  # 表结构没有变化时保留现有数据，变化时才恢复升级前的备份。
  before=$(cat "$dump.migrations")
  if [[ $before =~ ^[0-9]+$ ]]; then
    now=$(dc "$current" exec -T bi-meta psql -Xq -v ON_ERROR_STOP=1 -U bi -d bi -c \
      'copy (select installed_rank, version, description, script, checksum from flyway_schema_history where success order by installed_rank) to stdout' < /dev/null)
    before=$(legacy_migrations "$current" "$dump" "$before") ||
      { say "无法从旧备份核对迁移历史，保留当前版本和数据" >&2; exit 1; }
  else
    now=$(migrations "$current")
  fi
  mark_pending "$current" "$safety"
  if [ "$now" != "$before" ]; then restore "$current" "$dump"; fi
  if ! start "$previous"; then
    say "$previous 没有通过验收，恢复 $current" >&2
    recover "$current" || exit 1
    exit 3
  fi
  write_state current "$previous"
  rm -f "$root/previous" "$root/previous-dump" "$root/pending"
  echo "$(date -Is) rollback $current -> $previous ok" >> "$root/history"
  say "已回滚到 $previous，回滚前的数据库备份在 $safety"
}

# 只清理本工具传入的镜像、版本目录和备份，保留当前与上一个版本。
# 一小时内上传的可能属于正在排队的另一次部署，不能删。
prune() {
  local sha image keep project
  project=$(project)
  keep=" $(read_state current) $(read_state previous) "
  while read -r sha; do
    [[ $keep == *" $sha "* ]] && continue
    # 只移除自己的标签。其他测试环境也可能依赖上传时的提交标签。
    for image in api web; do
      docker image rm "ghcr.io/staff-os/agentic-bi-$image:$project-$sha" > /dev/null 2>&1 || true
    done
    rm -rf -- "$root/releases/$sha"
  done < <(find "$root/releases" -mindepth 1 -maxdepth 1 -type d -mmin +60 -printf '%f\n' | grep -E '^[0-9a-f]{40}$')
  find "$root/backups" -name '*.dump' -printf '%T@ %p\n' 2>/dev/null | sort -rn | tail -n +8 | cut -d' ' -f2- |
    while read -r sha; do [ "$sha" = "$(read_state previous-dump)" ] || rm -f -- "$sha" "$sha.migrations"; done
}

case $command in
  deploy) deploy "${2:-}" ;;
  rollback) rollback ;;
  status)
    [ ! -s "$root/pending" ] || echo "有未完成的恢复点，以下版本为最近记录"
    [ -s "$root/current" ] || { echo "还没有通过验收的版本"; exit 1; }
    echo "当前版本 $(read_state current)"
    echo "可回滚到 $(read_state previous)"
    tail -5 "$root/history" 2>/dev/null || true
    [ -z "$(read_state current)" ] || dc "$(read_state current)" ps < /dev/null
    ;;
  *) echo "未知命令 $command" >&2; exit 1 ;;
esac
