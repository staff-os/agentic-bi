#!/usr/bin/env bash
# One-click local launcher for agentic-bi (macOS / Linux, dev demo mode).
# Usage:
#   ./scripts/start.sh
#   ./scripts/start.sh --rebuild
#   ./scripts/start.sh --no-browser

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BACKEND_DIR="$REPO_ROOT/backend"
JAR_PATH="$BACKEND_DIR/bi-app/target/bi-app.jar"
WEB_DIR="$REPO_ROOT/frontend"
BACKEND_LOG="$REPO_ROOT/.server.log"

REBUILD=false
NO_BROWSER=false
BACKEND_ONLY=false
BACKEND_PORT=8080
FRONTEND_PORT=5173

while [[ $# -gt 0 ]]; do
  case "$1" in
    --rebuild) REBUILD=true; shift ;;
    --no-browser) NO_BROWSER=true; shift ;;
    --backend-only) BACKEND_ONLY=true; shift ;;
    --backend-port) BACKEND_PORT="$2"; shift 2 ;;
    --frontend-port) FRONTEND_PORT="$2"; shift 2 ;;
    -h|--help)
      echo "Usage: $0 [--rebuild] [--no-browser] [--backend-only] [--backend-port 8080] [--frontend-port 5173]"
      exit 0
      ;;
    *) echo "Unknown argument: $1" >&2; exit 1 ;;
  esac
done

step() { printf "\033[36m==> %s\033[0m\n" "$1"; }

step "Checking toolchain (JDK 21+, Node 24+)"
if ! command -v java >/dev/null 2>&1; then
  echo "Missing 'java'. Please install JDK 21+ (https://adoptium.net/)." >&2
  exit 1
fi
JAVA_MAJOR="$(java -version 2>&1 | head -n 1 | sed -E 's/.*"([0-9]+).*/\1/')"
if [[ "${JAVA_MAJOR:-0}" -lt 21 ]]; then
  echo "JDK 21+ is required (detected Java ${JAVA_MAJOR:-unknown})." >&2
  exit 1
fi

if [[ "$BACKEND_ONLY" == false ]]; then
  if ! command -v node >/dev/null 2>&1 || ! command -v npm >/dev/null 2>&1; then
    echo "Missing 'node'/'npm'. Please install Node.js 24+ (https://nodejs.org/)." >&2
    exit 1
  fi
fi

if [[ "$REBUILD" == true || ! -f "$JAR_PATH" ]]; then
  step "Building backend JAR (first run or --rebuild)"
  (cd "$BACKEND_DIR" && ./mvnw -q install -DskipTests -Dquality.skip=true)
fi

if [[ "$BACKEND_ONLY" == false && ! -d "$WEB_DIR/node_modules" ]]; then
  step "Installing frontend dependencies (frontend)"
  (cd "$WEB_DIR" && npm install)
fi

BACKEND_PID=""
FRONTEND_PID=""

cleanup() {
  echo ""
  step "Stopping agentic-bi services..."
  [[ -n "$FRONTEND_PID" ]] && kill "$FRONTEND_PID" 2>/dev/null || true
  [[ -n "$BACKEND_PID" ]] && kill "$BACKEND_PID" 2>/dev/null || true
}
trap cleanup INT TERM EXIT

step "Starting backend on http://localhost:${BACKEND_PORT} (profile: dev)"
(cd "$REPO_ROOT" && java -jar "$JAR_PATH" --spring.profiles.active=dev --server.port="$BACKEND_PORT") >"$BACKEND_LOG" 2>&1 &
BACKEND_PID=$!

HEALTH_URL="http://127.0.0.1:${BACKEND_PORT}/actuator/health"
READY=false
for _ in $(seq 1 90); do
  if ! kill -0 "$BACKEND_PID" 2>/dev/null; then
    tail -n 40 "$BACKEND_LOG" >&2 || true
    echo "Backend exited prematurely. Check $BACKEND_LOG." >&2
    exit 1
  fi
  if curl -fsS "$HEALTH_URL" >/dev/null 2>&1; then
    READY=true
    break
  fi
  sleep 1
done

if [[ "$READY" != true ]]; then
  echo "Backend did not become healthy within 90s. Check $BACKEND_LOG." >&2
  exit 1
fi

APP_URL="http://localhost:${BACKEND_PORT}"
if [[ "$BACKEND_ONLY" == false ]]; then
  APP_URL="http://localhost:${FRONTEND_PORT}"
  step "Starting frontend on ${APP_URL}"
  (cd "$WEB_DIR" && npm run dev -- --port "$FRONTEND_PORT" --strictPort) &
  FRONTEND_PID=$!
  sleep 2
fi

printf "\n\033[32m============================================================\033[0m\n"
printf "\033[32m  agentic-bi is running!\033[0m\n"
printf "  Web UI : %s\n" "$APP_URL"
printf "  API    : http://localhost:%s\n" "$BACKEND_PORT"
printf "  Logs   : %s\n\n" "$BACKEND_LOG"
printf "\033[33m  Demo accounts (one-click sign-in):\033[0m\n"
printf "    alice  - East China Analyst (row scope: area=华东)\n"
printf "    bob    - South China Analyst (row scope: area=华南)\n"
printf "    sam    - Data Steward (all regions, modeling, SQL, governance)\n"
printf "    ada    - Platform Admin (data permissions & full access)\n"
printf "    guest  - Viewer (read-only, clearance 0)\n\n"
printf "\033[33m  Try asking:\033[0m\n"
printf "    - 上周各大区GMV\n"
printf "    - 为什么上周华东GMV下滑了\n"
printf "    - 华东一区就是华东\n\n"
printf "  Press Ctrl+C to stop both services.\n"
printf "\033[32m============================================================\033[0m\n\n"

if [[ "$NO_BROWSER" == false && "$BACKEND_ONLY" == false ]]; then
  if command -v open >/dev/null 2>&1; then
    open "$APP_URL" >/dev/null 2>&1 || true
  elif command -v xdg-open >/dev/null 2>&1; then
    xdg-open "$APP_URL" >/dev/null 2>&1 || true
  fi
fi

wait
