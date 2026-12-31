#!/usr/bin/env bash
# 在测试机执行：release.sh deploy <40 位提交号> | rollback | status
# 退出码：0 成功，1 出错，3 目标版本未通过验收且已恢复原版本，4 未通过且没有可恢复的版本。
set -euo pipefail
umask 077
root=$(cd "$(dirname "$0")/../.." && pwd -P)
command=${1:-status}
mkdir -p "$root/backups" "$root/failures"
exec 9>>"$root/lock"
flock -w 900 9 || { echo "另一次部署仍在进行" >&2; exit 1; }

read_state() { cat "$root/$1" 2>/dev/null || true; }
say() { echo "[测试环境] $*"; }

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
  [ -f "$root/env" ] && return
  # 密钥只在测试机生成和保存，不经过开发机，也不输出。
  secret() { openssl rand -hex 24; }
  {
    # 按完整路径区分，不同上级目录下的同名目录不会共用容器和数据库。
    echo "BI_TEST_PROJECT=$(basename "$root")-$(printf %s "$root" | sha256sum | cut -c1-10)"
    echo "BI_DB_PASSWORD=$(secret)"
    echo "BI_JWT_SECRET=$(secret)"
    echo "BI_DATASOURCE_SECRET_KEY=$(openssl rand -base64 32)"
    echo "BI_AUTH_BOOTSTRAP_PASSWORD=Bi1-$(secret)"
    echo "BI_TEST_PASSWORD=Bi2-$(secret)"
    echo "BI_TEST_LISTEN=${BI_TEST_LISTEN:-127.0.0.1}"
    echo "BI_TEST_PORT=${BI_TEST_PORT:-8092}"
  } > "$root/env.tmp"
  mv "$root/env.tmp" "$root/env"
}

migrations() { dc "$1" exec -T bi-meta psql -U bi -d bi -Atc 'select count(*) from flyway_schema_history where success' < /dev/null; }

backup() {
  dc "$1" exec -T bi-meta pg_dump -U bi -d bi -Fc < /dev/null > "$2.tmp"
  # 备份必须能读出目录，否则不继续升级。
  dc "$1" exec -T bi-meta pg_restore -l < "$2.tmp" > /dev/null
  mv "$2.tmp" "$2"
}

restore() {
  say "恢复数据库"
  dc "$1" stop bi-web bi-api < /dev/null
  dc "$1" exec -T bi-meta dropdb -U bi --force --maintenance-db=postgres bi < /dev/null
  dc "$1" exec -T bi-meta createdb -U bi --maintenance-db=postgres bi < /dev/null
  dc "$1" exec -T bi-meta pg_restore -U bi -d bi --exit-on-error < "$2"
}

# 上次部署或回滚中途断开时，数据库可能已被另一个版本修改，先恢复当时的备份。
recover() {
  [ -s "$root/pending" ] || return 0
  say "上次操作没有完成，先恢复当时的数据库"
  dc "$1" up -d --wait --wait-timeout 60 bi-meta < /dev/null
  restore "$1" "$(cat "$root/pending")"
  rm -f "$root/pending"
}

start() {
  dc "$1" up -d --wait --wait-timeout 180 < /dev/null && python3 "$root/releases/$1/smoke.py" "$root/env"
}

deploy() {
  local sha=$1 current dump image project
  [[ $sha =~ ^[0-9a-f]{40}$ ]] || { echo "需要完整提交号" >&2; exit 1; }
  for image in api web; do
    docker image inspect "ghcr.io/staff-os/agentic-bi-$image:sha-$sha" > /dev/null || { echo "测试机缺少 $image 镜像" >&2; exit 1; }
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
    dc "$current" up -d --wait --wait-timeout 60 bi-meta < /dev/null
    recover "$current"
    dump="$root/backups/$(date +%Y%m%d%H%M%S)-before-${sha:0:12}.dump"
    say "备份数据库"
    backup "$current" "$dump"
    migrations "$current" > "$dump.migrations"
    echo "$dump" > "$root/pending"
  fi
  say "启动 $sha"
  if start "$sha"; then
    if [ -n "$current" ] && [ "$current" != "$sha" ]; then
      echo "$current" > "$root/previous"
      echo "$dump" > "$root/previous-dump"
    fi
    echo "$sha" > "$root/current"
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
  restore "$current" "$dump"
  rm -f "$root/pending"
  start "$current" || { say "原版本 $current 也没有恢复正常，需要人工处理" >&2; exit 1; }
  say "已恢复 $current" >&2
  exit 3
}

rollback() {
  local current previous dump safety now before
  current=$(read_state current)
  previous=$(read_state previous)
  dump=$(read_state previous-dump)
  [ -n "$previous" ] || { echo "没有可以回滚的版本" >&2; exit 1; }
  [ -s "$dump" ] || { echo "找不到升级前的备份 $dump" >&2; exit 1; }
  recover "$current"
  safety="$root/backups/$(date +%Y%m%d%H%M%S)-rollback-${current:0:12}.dump"
  backup "$current" "$safety"
  # 表结构没有变化时保留现有数据，变化时才恢复升级前的备份。
  now=$(migrations "$current")
  before=$(cat "$dump.migrations")
  echo "$safety" > "$root/pending"
  if [ "$now" != "$before" ]; then restore "$current" "$dump"; fi
  if ! start "$previous"; then
    say "$previous 没有通过验收，恢复 $current" >&2
    restore "$current" "$safety"
    rm -f "$root/pending"
    start "$current" || { say "$current 也没有恢复正常，需要人工处理，数据库备份在 $safety" >&2; exit 1; }
    exit 3
  fi
  echo "$previous" > "$root/current"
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
    # 先删自己的标签，再删传入时的标签。后者仍被其他容器使用时 docker 会拒绝。
    for image in api web; do
      docker image rm "ghcr.io/staff-os/agentic-bi-$image:$project-$sha" > /dev/null 2>&1 || true
      docker image rm "ghcr.io/staff-os/agentic-bi-$image:sha-$sha" > /dev/null 2>&1 || true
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
    echo "当前版本 $(read_state current)"
    echo "可回滚到 $(read_state previous)"
    tail -5 "$root/history" 2>/dev/null || true
    [ -z "$(read_state current)" ] || dc "$(read_state current)" ps < /dev/null
    ;;
  *) echo "未知命令 $command" >&2; exit 1 ;;
esac
