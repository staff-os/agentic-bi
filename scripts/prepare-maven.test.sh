#!/usr/bin/env bash
# 独立模拟 Wrapper 输出，检查首错、调用次数与传参，不访问网络。
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
mkdir "$tmp/scripts" "$tmp/backend"
cp "$(dirname "$0")/prepare-maven.sh" "$tmp/scripts/"
cd "$tmp"
printf '#!/bin/sh\nexit 0\n' > sleep
cat > backend/mvnw <<'EOF'
#!/usr/bin/env bash
set -eu
[[ $# == 1 && $1 == --version && $MVNW_VERBOSE == true ]]
echo "$1" >> calls
echo "wrapper attempt $(wc -l < calls)"
case "$CASE" in
  ready) exit 0 ;;
  recovered)
    if [[ $(wc -l < calls) == 2 ]]; then exit 0; fi
    echo 'ERROR 429: Too Many Requests.'
    echo 'wget: Failed to fetch maven.zip' ;;
  timeout)
    echo 'curl: (28) Connection timed out'
    echo 'curl: Failed to fetch maven.zip' ;;
  missing)
    echo 'ERROR 404: Not Found.'
    echo 'wget: Failed to fetch maven.zip' ;;
  checksum) echo 'Error: Failed to validate Maven distribution SHA-256' ;;
  other) echo 'Connection reset' ;;
esac
exit 12
EOF
chmod +x sleep backend/mvnw
export PATH="$PWD:$PATH"
check() {
  local status=0
  : > backend/calls
  CASE="$1" bash scripts/prepare-maven.sh > output 2>&1 || status=$?
  if [[ $status != "$2" || $(wc -l < backend/calls) -ne $3 ]] || ! grep -q 'wrapper attempt 1' output; then
    echo "$1 失败，退出码 $status" >&2
    cat output >&2
    exit 1
  fi
}
check ready 0 1
check recovered 0 2
check timeout 12 3
check missing 12 1
check checksum 12 1
check other 12 1
echo 'Maven 发行包预取的 6 项检查通过'
