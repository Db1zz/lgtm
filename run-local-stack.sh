#!/usr/bin/env bash

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BACKEND_DIR="$ROOT_DIR/app/backend"
FRONTEND_DIR="$ROOT_DIR/app/frontend"
BACKEND_CONTAINER="lgtm-backend-local"
FRONTEND_CONTAINER="lgtm-frontend-local"

PIDS=()
STARTED_CONTAINERS=()
CHECK_ONLY=false
LOG_DIR="$(mktemp -d "${TMPDIR:-/tmp}/lgtm-stack.XXXXXX")"
BACKEND_LOG="$LOG_DIR/backend.log"
FRONTEND_LOG="$LOG_DIR/frontend.log"

prefix_stream() {
  local label="$1"
  local color="$2"

  while IFS= read -r line; do
    printf "\033[%sm[%s]\033[0m %s\n" "$color" "$label" "$line"
  done
}

print_log_headers() {
  echo ""
  printf "\033[1;31m──────────────────── Backend log ────────────────────\033[0m\n"
  printf "\033[1;36m──────────────────── Frontend log ────────────────────\033[0m\n"
  echo ""
}

if [[ "${1:-}" == "--check" || "${1:-}" == "-c" ]]; then
  CHECK_ONLY=true
elif [[ $# -gt 0 ]]; then
  echo "Usage: $0 [--check]" >&2
  exit 2
fi

cleanup() {
  for pid in "${PIDS[@]:-}"; do
    kill "$pid" 2>/dev/null || true
  done

  sleep 1

  if command -v docker >/dev/null 2>&1; then
    for container in "${STARTED_CONTAINERS[@]:-}"; do
      docker rm -f "$container" >/dev/null 2>&1 || true
    done
  fi

  for pid in "${PIDS[@]:-}"; do
    wait "$pid" 2>/dev/null || true
  done

  rm -rf "$LOG_DIR"
}

handle_interrupt() {
  echo ""
  echo "Stopping LGTM stack..."
  cleanup
  trap - EXIT INT TERM
  exit 130
}
trap handle_interrupt INT TERM
trap cleanup EXIT

find_java25() {
  local candidate
  local major

  is_java_major() {
    [[ -x "$1" ]] &&
      major=$("$1" -version 2>&1 | sed -n '1{s/.*"\([0-9][0-9]*\).*/\1/p;}') &&
      [[ "$major" == "25" ]]
  }

  if [[ -n "${JAVA_HOME:-}" ]] && is_java_major "$JAVA_HOME/bin/java"; then
    echo "$JAVA_HOME"
    return
  fi

  if command -v java >/dev/null 2>&1; then
    candidate=$(command -v java)
    while [[ -L "$candidate" ]]; do
      candidate=$(readlink "$candidate")
      [[ "$candidate" == /* ]] || candidate="$(dirname "$(command -v java)")/$candidate"
    done
    if is_java_major "$candidate"; then
      echo "$(cd "$(dirname "$(dirname "$candidate")")" && pwd)"
      return
    fi
  fi

  if [[ -d "$HOME/.jdk" ]]; then
    while IFS= read -r candidate; do
      if is_java_major "$candidate"; then
        echo "$(cd "$(dirname "$(dirname "$candidate")")" && pwd)"
        return
      fi
    done < <(find "$HOME/.jdk" -type f -path '*/bin/java' -perm -111 2>/dev/null | sort)
  fi

  if [[ "$(uname -s)" == "Darwin" ]] && command -v /usr/libexec/java_home >/dev/null 2>&1; then
    candidate=$(/usr/libexec/java_home -v25 2>/dev/null || true)
    if [[ -n "$candidate" ]] && is_java_major "$candidate/bin/java"; then
      echo "$candidate"
      return
    fi
  fi

  for candidate in "$HOME"/.jdk/*/Contents/Home "$HOME"/.jdk/*/*/Contents/Home /opt/homebrew/opt/openjdk@25/libexec /usr/local/opt/openjdk@25/libexec; do
    if is_java_major "$candidate/bin/java"; then
      echo "$candidate"
      return
    fi
  done
}

node_major() {
  if command -v node >/dev/null 2>&1; then
    node -p 'process.versions.node.split(".")[0]' 2>/dev/null || echo 0
  else
    echo 0
  fi
}

java_major() {
  local java_bin="${1:-}"
  if [[ -n "$java_bin" && -x "$java_bin" ]]; then
    "$java_bin" -version 2>&1 | sed -n '1{s/.*"\([0-9][0-9]*\).*/\1/p;}'
  elif command -v java >/dev/null 2>&1; then
    java -version 2>&1 | sed -n '1{s/.*"\([0-9][0-9]*\).*/\1/p;}'
  else
    echo 0
  fi
}

ensure_docker() {
  if ! command -v docker >/dev/null 2>&1; then
    echo "Error: Docker is required for container fallback, but Docker is not installed." >&2
    echo "Install Docker Desktop or Docker Engine, then run this script again." >&2
    exit 1
  fi

  if docker info >/dev/null 2>&1; then
    return
  fi

  if [[ "$CHECK_ONLY" == "true" ]]; then
    echo "Docker daemon is stopped."
    return
  fi

  echo "Docker daemon is stopped. Starting Docker..."

  if [[ "$(uname -s)" == "Darwin" ]]; then
    if [[ -d "/Applications/Docker.app" ]] && command -v open >/dev/null 2>&1; then
      open -a Docker
    else
      echo "Error: Docker Desktop is not installed at /Applications/Docker.app." >&2
      exit 1
    fi
  elif command -v colima >/dev/null 2>&1; then
    colima start
  elif command -v systemctl >/dev/null 2>&1; then
    systemctl start docker 2>/dev/null || systemctl --user start docker-desktop 2>/dev/null || true
  fi

  for _ in {1..60}; do
    if docker info >/dev/null 2>&1; then
      echo "Docker daemon is ready."
      return
    fi
    sleep 1
  done

  echo "Error: Docker was found but the daemon could not be started." >&2
  echo "Start Docker manually, then run this script again." >&2
  exit 1
}

JAVA25_HOME="$(find_java25 || true)"
BACKEND_MODE="container"
BACKEND_REASONS=()

if [[ -z "$JAVA25_HOME" ]]; then
  CURRENT_JAVA="$(java_major || echo 0)"
  if command -v java >/dev/null 2>&1; then
    BACKEND_REASONS+=("Java 25 was not found (current Java major: $CURRENT_JAVA)")
  else
    BACKEND_REASONS+=("Java is not installed")
  fi
fi
if [[ ! -x "$BACKEND_DIR/mvnw" ]]; then
  BACKEND_REASONS+=("Backend Maven wrapper is missing or not executable")
fi
if ! command -v em++ >/dev/null 2>&1; then
  BACKEND_REASONS+=("Emscripten compiler 'em++' is not on PATH")
fi

if [[ ${#BACKEND_REASONS[@]} -eq 0 ]]; then
  BACKEND_MODE="local"
fi

FRONTEND_MODE="container"
FRONTEND_REASONS=()

CURRENT_NODE="$(node_major)"
if [[ "$CURRENT_NODE" -lt 26 ]]; then
  if command -v node >/dev/null 2>&1; then
    FRONTEND_REASONS+=("Node.js 26 or newer is required (current major: $CURRENT_NODE)")
  else
    FRONTEND_REASONS+=("Node.js is not installed")
  fi
fi
if ! command -v npm >/dev/null 2>&1; then
  FRONTEND_REASONS+=("npm is not installed")
fi
if [[ ! -d "$FRONTEND_DIR/node_modules" ]]; then
  FRONTEND_REASONS+=("Frontend dependencies are not installed (node_modules is missing)")
fi

if [[ ${#FRONTEND_REASONS[@]} -eq 0 ]]; then
  FRONTEND_MODE="local"
fi

if [[ "$BACKEND_MODE" == "container" || "$FRONTEND_MODE" == "container" ]]; then
  ensure_docker
fi

echo "Local dependency evaluation:"
echo "  Backend:  $BACKEND_MODE"
if [[ "$BACKEND_MODE" == "container" ]]; then
  for reason in "${BACKEND_REASONS[@]}"; do
    echo "    - $reason"
  done
else
  echo "    - Java 25 found, Maven wrapper present, and em++ found"
fi
echo "  Frontend: $FRONTEND_MODE"
if [[ "$FRONTEND_MODE" == "container" ]]; then
  for reason in "${FRONTEND_REASONS[@]}"; do
    echo "    - $reason"
  done
else
  echo "    - Node $(node --version), npm, and frontend dependencies found"
fi

if [[ "$CHECK_ONLY" == "true" ]]; then
  echo ""
  echo "Check complete. No processes or containers were started."
  exit 0
fi

if [[ "$BACKEND_MODE" == "container" ]]; then
  echo "Building backend container..."
  docker rm -f "$BACKEND_CONTAINER" >/dev/null 2>&1 || true
  docker build --platform linux/amd64 -t lgtm-backend:local "$BACKEND_DIR"
  docker run --detach --platform linux/amd64 \
    --name "$BACKEND_CONTAINER" \
    --publish 8080:8080 \
    lgtm-backend:local >/dev/null
  STARTED_CONTAINERS+=("$BACKEND_CONTAINER")
  docker logs --follow "$BACKEND_CONTAINER" 2>&1 |
    prefix_stream "BE" "1;31" &
  PIDS+=("$!")
else
  echo "Starting backend locally..."
  (
    cd "$BACKEND_DIR"
    export JAVA_HOME="$JAVA25_HOME"
    export PATH="$JAVA25_HOME/bin:$PATH"
    exec ./mvnw spring-boot:run
  ) >"$BACKEND_LOG" 2>&1 &
  PIDS+=("$!")
  tail -n +1 -F "$BACKEND_LOG" 2>/dev/null |
    prefix_stream "BE" "1;31" &
  PIDS+=("$!")
fi

if [[ "$FRONTEND_MODE" == "container" ]]; then
  echo "Building frontend container..."
  docker rm -f "$FRONTEND_CONTAINER" >/dev/null 2>&1 || true
  docker build \
    --build-arg BACKEND_URL=http://host.docker.internal:8080 \
    -t lgtm-frontend:local \
    "$FRONTEND_DIR"
  docker run --detach \
    --name "$FRONTEND_CONTAINER" \
    --publish 3000:3000 \
    --add-host=host.docker.internal:host-gateway \
    lgtm-frontend:local >/dev/null
  STARTED_CONTAINERS+=("$FRONTEND_CONTAINER")
  docker logs --follow "$FRONTEND_CONTAINER" 2>&1 |
    prefix_stream "FE" "1;36" &
  PIDS+=("$!")
else
  echo "Starting frontend locally..."
  (
    cd "$FRONTEND_DIR"
    export BACKEND_URL="${BACKEND_URL:-http://localhost:8080}"
    exec npm run dev
  ) >"$FRONTEND_LOG" 2>&1 &
  PIDS+=("$!")
  tail -n +1 -F "$FRONTEND_LOG" 2>/dev/null |
    prefix_stream "FE" "1;36" &
  PIDS+=("$!")
fi

echo ""
echo "Frontend: http://localhost:3000"
echo "Backend:  http://localhost:8080"
echo "Press Ctrl+C to stop the stack."
print_log_headers

wait
