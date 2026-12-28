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
COMPOSE_STARTED=false
COMPILER_STARTED=false
OBSERVABILITY_STARTED=false
NATIVE_COMPILER=false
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

for argument in "$@"; do
  case "$argument" in
    --check|-c) CHECK_ONLY=true ;;
    --native-compiler) NATIVE_COMPILER=true ;;
    *) echo "Usage: $0 [--check] [--native-compiler]" >&2; exit 2 ;;
  esac
done

cleanup() {
  if [[ "$OBSERVABILITY_STARTED" == true ]]; then
    if ! docker compose -f "$ROOT_DIR/observability/compose.yaml" stop observability; then
      echo "Error: could not stop observability." >&2
    fi
  fi
  if [[ "$COMPILER_STARTED" == true ]]; then
    if ! docker compose "${COMPOSE_ARGS[@]}" stop compiler; then
      echo "Error: could not stop the compiler sandbox." >&2
    fi
  fi
  for pid in "${PIDS[@]:-}"; do
    kill "$pid" 2>/dev/null || true
  done

  sleep 1

  if command -v docker >/dev/null 2>&1; then
    for container in "${STARTED_CONTAINERS[@]:-}"; do
      [[ -n "$container" ]] || continue
      docker rm -f "$container" >/dev/null 2>&1 || true
    done
  fi

  for pid in "${PIDS[@]:-}"; do
    wait "$pid" 2>/dev/null || true
  done

  rm -f "$BACKEND_LOG" "$FRONTEND_LOG" "$LOG_DIR/backend-otel.env"
  if [[ -n "${COMPILER_JOB_DIR:-}" && -d "$COMPILER_JOB_DIR" ]]; then
    rm -f "$COMPILER_JOB_DIR/.lock" "$COMPILER_JOB_DIR/.worker-ready"
    if ! rmdir "$COMPILER_JOB_DIR"; then
      echo "Warning: compiler job files remain in $COMPILER_JOB_DIR." >&2
    fi
  fi
  rmdir "$LOG_DIR"
}

handle_interrupt() {
  trap - EXIT
  trap '' INT TERM
  echo ""
  echo "Stopping LGTM stack..."
  cleanup
  if [[ "$COMPOSE_STARTED" == true ]]; then
    if ! docker compose "${COMPOSE_ARGS[@]}" stop ipfs postgres keycloak keycloak-db; then
      echo "Error: could not stop the Compose services." >&2
    fi
  fi
  exit 130
}
trap handle_interrupt INT TERM
trap cleanup EXIT

if [[ ! -r "$ROOT_DIR/infra/local-config.sh" ]]; then
  echo "Error: local configuration helper $ROOT_DIR/infra/local-config.sh is missing or unreadable." >&2
  exit 1
fi
source "$ROOT_DIR/infra/local-config.sh"
load_google_credentials "$ROOT_DIR/.env.google"
export KEYCLOAK_PORT="${KEYCLOAK_PORT:-8082}"
export AUTH_KEYCLOAK_PUBLIC_URL="${AUTH_KEYCLOAK_PUBLIC_URL:-http://localhost:$KEYCLOAK_PORT}"

find_java_home() {
  local candidate target major
  for candidate in "${JAVA_HOME:-}" "$(command -v java 2>/dev/null || true)" \
      "$(/usr/libexec/java_home -v25 2>/dev/null || true)" \
      /opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
      /usr/local/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
      /opt/homebrew/opt/openjdk /usr/local/opt/openjdk; do
    [[ -n "$candidate" ]] || continue
    if [[ -d "$candidate" ]]; then
      candidate="$candidate/bin/java"
    fi
    while [[ -L "$candidate" ]]; do
      target="$(readlink "$candidate")"
      if [[ "$target" == /* ]]; then
        candidate="$target"
      else
        candidate="$(dirname "$candidate")/$target"
      fi
    done
    [[ -x "$candidate" && -x "$(dirname "$candidate")/javac" ]] || continue
    major="$("$candidate" -version 2>&1 | sed -n '1{s/.*"\([0-9][0-9]*\).*/\1/p;}')"
    if [[ "$major" =~ ^[0-9]+$ && "$major" -ge 25 ]]; then
      (cd "$(dirname "$candidate")/.." && pwd -P)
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

ensure_docker() {
  if ! command -v docker >/dev/null 2>&1; then
    echo "Error: Docker is required for IPFS and container fallback, but Docker is not installed." >&2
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

JAVA_HOME_LOCAL="$(find_java_home || true)"
BACKEND_MODE="container"
BACKEND_REASONS=()
if [[ -z "$JAVA_HOME_LOCAL" ]]; then
  BACKEND_REASONS+=("JDK 25 or newer was not found")
fi
if [[ ! -x "$BACKEND_DIR/mvnw" ]]; then
  BACKEND_REASONS+=("Backend Maven wrapper is missing or not executable")
fi
if [[ -n "${BACKEND_ENV_FILE:-}" ]]; then
  BACKEND_REASONS+=("BACKEND_ENV_FILE requires the container backend")
fi
if [[ ${#BACKEND_REASONS[@]} -eq 0 ]]; then
  BACKEND_MODE="local"
fi

if [[ "$NATIVE_COMPILER" == true ]]; then
  if [[ "$(uname -s)" != "Darwin" || "$BACKEND_MODE" != "local" ]] ||
     ! command -v sandbox-exec >/dev/null 2>&1 ||
     ! command -v "${WASM_EMXX:-em++}" >/dev/null 2>&1; then
    echo "Error: --native-compiler requires macOS, a local backend, sandbox-exec, and Emscripten." >&2
    exit 1
  fi
  echo "Warning: native compiler mode cannot enforce a hard compiler memory limit." >&2
else
  export COMPILER_JOB_DIR="$LOG_DIR/compiler"
  mkdir "$COMPILER_JOB_DIR"
  export COMPILER_UID="$(id -u)" COMPILER_GID="$(id -g)"
  if [[ "$COMPILER_UID" == 0 ]]; then
    echo "Error: the compiler sandbox cannot run as root." >&2
    exit 1
  fi
fi

COMPOSE_ARGS=(-f "$ROOT_DIR/compose.yaml")
if [[ "$BACKEND_MODE" == "local" ]]; then
  export IPFS_API_PORT="${IPFS_API_PORT:-5001}"
  export DATABASE_PORT="${DATABASE_PORT:-5432}"
  COMPOSE_ARGS+=(-f "$ROOT_DIR/infra/compose.local.yaml")
fi
if [[ "$NATIVE_COMPILER" != true ]]; then
  COMPOSE_ARGS+=(-f "$ROOT_DIR/infra/compose.compiler.yaml")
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
elif [[ ! -f "$FRONTEND_DIR/node_modules/geist/package.json" || ! -f "$FRONTEND_DIR/node_modules/monaco-editor/min/vs/loader.js" ]]; then
  FRONTEND_REASONS+=("Frontend dependencies are incomplete (run npm ci in app/frontend)")
fi

if [[ ${#FRONTEND_REASONS[@]} -eq 0 ]]; then
  FRONTEND_MODE="local"
fi

ensure_docker

echo "Local dependency evaluation:"
echo "  IPFS:     Docker Compose"
echo "  Grafana:  Docker Compose"
echo "  Backend:  $BACKEND_MODE"
if [[ "$BACKEND_MODE" == "container" ]]; then
  for reason in "${BACKEND_REASONS[@]}"; do
    echo "    - $reason"
  done
else
  echo "    - JDK 25 or newer and Maven wrapper found"
fi
if [[ "$NATIVE_COMPILER" == true ]]; then
  echo "  Compiler: macOS native sandbox (no hard memory limit)"
else
  echo "  Compiler: isolated container"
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

BACKEND_PORT="${SERVER_PORT:-8080}"
FRONTEND_PORT="${PORT:-3000}"
GRAFANA_PORT="${GRAFANA_PORT:-3300}"
OTEL_PORT="${OTEL_PORT:-4318}"
if [[ "$BACKEND_MODE" == "container" ]] && docker container inspect "$BACKEND_CONTAINER" >/dev/null 2>&1; then
  echo "Error: container $BACKEND_CONTAINER already exists; stop or rename it before starting." >&2
  exit 1
fi
if [[ "$FRONTEND_MODE" == "container" ]] && docker container inspect "$FRONTEND_CONTAINER" >/dev/null 2>&1; then
  echo "Error: container $FRONTEND_CONTAINER already exists; stop or rename it before starting." >&2
  exit 1
fi

RESET_MARKER="$ROOT_DIR/.env.local-stack.reset-pending"
if [[ -L "$RESET_MARKER" || ( -e "$RESET_MARKER" && ! -f "$RESET_MARKER" ) ]]; then
  echo "Error: local database reset marker must be a regular file." >&2
  exit 1
fi
if [[ ! -e "$ROOT_DIR/.env.local-stack" ]]; then
  : > "$RESET_MARKER"
fi
configure_local_environment "$ROOT_DIR/.env.local-stack"
configure_grafana_password "$ROOT_DIR/.env.grafana"
export AUTH_FRONTEND_URL="${AUTH_FRONTEND_URL:-http://localhost:$FRONTEND_PORT}"
BACKEND_COOKIE_SECURE=true
if [[ "$AUTH_FRONTEND_URL" =~ ^http://(localhost|127[.]0[.]0[.]1)(:[0-9]+)?/?$ ]]; then
  BACKEND_COOKIE_SECURE=false
fi
if [[ -f "$RESET_MARKER" ]]; then
  reset_local_databases "$ROOT_DIR/compose.yaml"
  rm -f "$RESET_MARKER"
fi

echo "Starting IPFS, PostgreSQL, and Keycloak..."
COMPOSE_STARTED=true
docker compose "${COMPOSE_ARGS[@]}" up -d ipfs postgres keycloak
echo "Starting observability..."
OBSERVABILITY_STARTED=true
docker compose -f "$ROOT_DIR/observability/compose.yaml" up -d observability
OBSERVABILITY_CONTAINER="$(docker compose -f "$ROOT_DIR/observability/compose.yaml" ps -q observability)"
if [[ -z "$OBSERVABILITY_CONTAINER" ]]; then
  echo "Error: observability container was not started." >&2
  exit 1
fi
OBSERVABILITY_READY=false
for _ in {1..120}; do
  OBSERVABILITY_HEALTH="$(docker inspect --format '{{.State.Health.Status}}' "$OBSERVABILITY_CONTAINER")"
  case "$OBSERVABILITY_HEALTH" in
    healthy) OBSERVABILITY_READY=true; break ;;
    unhealthy) break ;;
  esac
  sleep 1
done
if [[ "$OBSERVABILITY_READY" != true ]]; then
  echo "Error: observability did not become ready." >&2
  docker compose -f "$ROOT_DIR/observability/compose.yaml" logs observability >&2
  exit 1
fi
if [[ "$NATIVE_COMPILER" != true ]]; then
  COMPILER_STARTED=true
  docker compose "${COMPOSE_ARGS[@]}" up -d --build compiler
  for _ in {1..30}; do
    [[ -f "$COMPILER_JOB_DIR/.worker-ready" ]] && break
    if [[ "$(docker inspect --format '{{.State.Running}}' "$(docker compose "${COMPOSE_ARGS[@]}" ps -q compiler)")" != "true" ]]; then
      echo "Error: compiler sandbox stopped during startup." >&2
      docker compose "${COMPOSE_ARGS[@]}" logs compiler >&2
      exit 1
    fi
    sleep 1
  done
  if [[ ! -f "$COMPILER_JOB_DIR/.worker-ready" ]]; then
    echo "Error: compiler sandbox did not become ready." >&2
    exit 1
  fi
fi

for _ in {1..120}; do
  if [[ "$(docker inspect --format '{{.State.Health.Status}}' "$(docker compose "${COMPOSE_ARGS[@]}" ps -q postgres)")" == "healthy" ]] &&
     curl --silent --fail --max-time 2 "http://127.0.0.1:$KEYCLOAK_PORT/realms/lgtm/.well-known/openid-configuration" >/dev/null; then
    break
  fi
  sleep 1
done
if [[ "$(docker inspect --format '{{.State.Health.Status}}' "$(docker compose "${COMPOSE_ARGS[@]}" ps -q postgres)")" != "healthy" ]] ||
   ! curl --silent --fail --max-time 2 "http://127.0.0.1:$KEYCLOAK_PORT/realms/lgtm/.well-known/openid-configuration" >/dev/null; then
  echo "Error: PostgreSQL or Keycloak did not become ready." >&2
  exit 1
fi

GATEWAY_BINDING="$(docker compose "${COMPOSE_ARGS[@]}" port ipfs 8080)"
GATEWAY_PORT="${GATEWAY_BINDING##*:}"
if [[ "$BACKEND_MODE" == "container" ]]; then
  IPFS_CONTAINER="$(docker compose "${COMPOSE_ARGS[@]}" ps -q ipfs)"
  IPFS_NETWORK="$(docker inspect --format '{{range $name, $network := .NetworkSettings.Networks}}{{$name}}{{end}}' "$IPFS_CONTAINER")"
fi
IDENTITY_NETWORK="${LGTM_DOCKER_NETWORK:-lgtm-local}-identity"

if [[ "$BACKEND_MODE" == "container" ]]; then
  echo "Building backend container..."
  docker build --platform "${BACKEND_DOCKER_PLATFORM:-linux/amd64}" -t lgtm-backend:local "$BACKEND_DIR"
  printf '%s\n' \
    'OTEL_SERVICE_NAME=lgtm-backend' \
    'OTEL_EXPORTER_OTLP_ENDPOINT=http://observability:4318' \
    'OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf' \
    'OTEL_METRIC_EXPORT_INTERVAL=10000' \
    'OTEL_TRACES_SAMPLER=always_on' > "$LOG_DIR/backend-otel.env"
  BACKEND_ENV_ARGS=(--env-file "$LOG_DIR/backend-otel.env")
  if [[ -n "${BACKEND_ENV_FILE:-}" ]]; then
    BACKEND_ENV_ARGS+=(--env-file "$BACKEND_ENV_FILE")
  fi
  BACKEND_ENV_ARGS+=(
    --env DATABASE_PASSWORD
    --env KEYCLOAK_CLIENT_SECRET
    --env KEYCLOAK_ADMIN_CLIENT_SECRET
    --env AUTH_FRONTEND_URL
    --env AUTH_KEYCLOAK_PUBLIC_URL
    --env AUTH_GOOGLE_ENABLED
    --env GOOGLE_CLIENT_ID
    --env GOOGLE_CLIENT_SECRET
  )
  if [[ -n "${DATABASE_URL+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env DATABASE_URL)
  fi
  if [[ -n "${DATABASE_USER+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env DATABASE_USER)
  fi
  if [[ -n "${AUTH_KEYCLOAK_INTERNAL_URL+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env AUTH_KEYCLOAK_INTERNAL_URL)
  fi
  if [[ -n "${AUTH_COOKIE_SECURE+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "AUTH_COOKIE_SECURE=$AUTH_COOKIE_SECURE")
  fi
  if [[ -n "${WASM_COMPILATION_TIMEOUT+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "WASM_COMPILATION_TIMEOUT=$WASM_COMPILATION_TIMEOUT")
  fi
  if [[ -n "${WASM_EXECUTION_TIMEOUT+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "WASM_EXECUTION_TIMEOUT=$WASM_EXECUTION_TIMEOUT")
  fi
  if [[ -n "${WASM_MEMORY_LIMIT+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "WASM_MEMORY_LIMIT=$WASM_MEMORY_LIMIT")
  fi
  if [[ -n "${WASM_OUTPUT_LIMIT+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "WASM_OUTPUT_LIMIT=$WASM_OUTPUT_LIMIT")
  fi
  if [[ -n "${SERVER_ADDRESS+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "SERVER_ADDRESS=$SERVER_ADDRESS")
  fi
  if [[ -n "${SPRING_PROFILES_ACTIVE+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "SPRING_PROFILES_ACTIVE=$SPRING_PROFILES_ACTIVE")
  fi
  if [[ -n "${JAVA_TOOL_OPTIONS+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "JAVA_TOOL_OPTIONS=$JAVA_TOOL_OPTIONS")
  fi
  if [[ -n "${OTEL_SERVICE_NAME+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env OTEL_SERVICE_NAME)
  fi
  if [[ -n "${OTEL_EXPORTER_OTLP_ENDPOINT+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env OTEL_EXPORTER_OTLP_ENDPOINT)
  fi
  if [[ -n "${OTEL_EXPORTER_OTLP_PROTOCOL+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env OTEL_EXPORTER_OTLP_PROTOCOL)
  fi
  if [[ -n "${OTEL_METRIC_EXPORT_INTERVAL+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env OTEL_METRIC_EXPORT_INTERVAL)
  fi
  if [[ -n "${OTEL_TRACES_SAMPLER+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env OTEL_TRACES_SAMPLER)
  fi
  if [[ -n "${IPFS_API_TIMEOUT+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "IPFS_API_TIMEOUT=$IPFS_API_TIMEOUT")
  fi
  # The defaults come first, so that BACKEND_ENV_FILE and then exported variables can replace them.
  BACKEND_IPFS_ARGS=(
    --env "IPFS_API_URL=${IPFS_API_URL:-http://ipfs:5001}"
    --env "IPFS_GATEWAY_URL=${IPFS_GATEWAY_URL:-http://localhost:$GATEWAY_PORT}"
  )
  if [[ -n "${IPFS_API_URL+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "IPFS_API_URL=$IPFS_API_URL")
  fi
  if [[ -n "${IPFS_GATEWAY_URL+x}" ]]; then
    BACKEND_ENV_ARGS+=(--env "IPFS_GATEWAY_URL=$IPFS_GATEWAY_URL")
  fi
  docker create --platform "${BACKEND_DOCKER_PLATFORM:-linux/amd64}" \
    --name "$BACKEND_CONTAINER" \
    --user "$COMPILER_UID:$COMPILER_GID" \
    --publish "127.0.0.1:$BACKEND_PORT:$BACKEND_PORT" \
    --network "$IPFS_NETWORK" \
    --mount "type=bind,src=$COMPILER_JOB_DIR,dst=/compiler-jobs" \
    --entrypoint java \
    --env "AUTH_COOKIE_SECURE=$BACKEND_COOKIE_SECURE" \
    "${BACKEND_IPFS_ARGS[@]}" \
    "${BACKEND_ENV_ARGS[@]}" \
    --env "WASM_COMPILER_JOB_DIRECTORY=/compiler-jobs" \
    --env "WASM_COMPILER_MODE=container" \
    --env "SERVER_PORT=$BACKEND_PORT" \
    lgtm-backend:local -javaagent:/app/opentelemetry-javaagent.jar -jar /app/app.jar >/dev/null
  STARTED_CONTAINERS+=("$BACKEND_CONTAINER")
  docker network connect "$IDENTITY_NETWORK" "$BACKEND_CONTAINER"
  docker start "$BACKEND_CONTAINER" >/dev/null
  docker logs --follow "$BACKEND_CONTAINER" 2>&1 |
    prefix_stream "BE" "1;31" &
  PIDS+=("$!")
else
  echo "Starting backend locally..."
  echo "Preparing the OpenTelemetry Java agent..."
  (
    cd "$BACKEND_DIR"
    export JAVA_HOME="$JAVA_HOME_LOCAL"
    export PATH="$JAVA_HOME/bin:$PATH"
    ./mvnw -q dependency:copy@copy-opentelemetry-agent
  )
  if [[ ! -f "$BACKEND_DIR/target/opentelemetry-javaagent.jar" ]]; then
    echo "Error: OpenTelemetry Java agent was not installed." >&2
    exit 1
  fi
  (
    cd "$BACKEND_DIR"
    export JAVA_HOME="$JAVA_HOME_LOCAL"
    export PATH="$JAVA_HOME/bin:$PATH"
    export SERVER_PORT="$BACKEND_PORT"
    if [[ "$NATIVE_COMPILER" == true ]]; then
      export WASM_COMPILER_MODE=native
    else
      export WASM_COMPILER_MODE=container
      export WASM_COMPILER_JOB_DIRECTORY="$COMPILER_JOB_DIR"
    fi
    if [[ "$FRONTEND_MODE" == "container" ]]; then
      export SERVER_ADDRESS="${SERVER_ADDRESS:-0.0.0.0}"
    else
      export SERVER_ADDRESS="${SERVER_ADDRESS:-127.0.0.1}"
    fi
    export AUTH_COOKIE_SECURE="${AUTH_COOKIE_SECURE:-$BACKEND_COOKIE_SECURE}"
    export AUTH_KEYCLOAK_INTERNAL_URL="${AUTH_KEYCLOAK_INTERNAL_URL:-http://127.0.0.1:$KEYCLOAK_PORT}"
    export DATABASE_URL="${DATABASE_URL:-jdbc:postgresql://127.0.0.1:$DATABASE_PORT/lgtm}"
    export IPFS_API_URL="${IPFS_API_URL:-http://127.0.0.1:$IPFS_API_PORT}"
    export IPFS_GATEWAY_URL="${IPFS_GATEWAY_URL:-http://localhost:$GATEWAY_PORT}"
    export OTEL_SERVICE_NAME="${OTEL_SERVICE_NAME:-lgtm-backend}"
    export OTEL_EXPORTER_OTLP_ENDPOINT="${OTEL_EXPORTER_OTLP_ENDPOINT:-http://127.0.0.1:$OTEL_PORT}"
    export OTEL_EXPORTER_OTLP_PROTOCOL="${OTEL_EXPORTER_OTLP_PROTOCOL:-http/protobuf}"
    export OTEL_METRIC_EXPORT_INTERVAL="${OTEL_METRIC_EXPORT_INTERVAL:-10000}"
    export OTEL_TRACES_SAMPLER="${OTEL_TRACES_SAMPLER:-always_on}"
    exec ./mvnw spring-boot:run "-Dspring-boot.run.agents=$BACKEND_DIR/target/opentelemetry-javaagent.jar"
  ) >"$BACKEND_LOG" 2>&1 &
  BACKEND_PID="$!"
  PIDS+=("$BACKEND_PID")
  tail -n +1 -F "$BACKEND_LOG" > >(prefix_stream "BE" "1;31") 2>/dev/null &
  PIDS+=("$!")
fi

for _ in {1..120}; do
  if curl --silent --fail --max-time 2 "http://127.0.0.1:$BACKEND_PORT/api/auth/session" >/dev/null; then
    break
  fi
  if [[ "$BACKEND_MODE" == "container" ]] &&
     [[ "$(docker inspect --format '{{.State.Running}}' "$BACKEND_CONTAINER")" != "true" ]]; then
    echo "Error: backend container stopped during startup." >&2
    docker logs "$BACKEND_CONTAINER" >&2
    exit 1
  fi
  if [[ "$BACKEND_MODE" == "local" ]] && ! kill -0 "$BACKEND_PID" 2>/dev/null; then
    echo "Error: local backend stopped during startup." >&2
    tail -n 40 "$BACKEND_LOG" >&2
    exit 1
  fi
  sleep 1
done
if ! curl --silent --fail --max-time 2 "http://127.0.0.1:$BACKEND_PORT/api/auth/session" >/dev/null; then
  echo "Error: backend did not become ready." >&2
  if [[ "$BACKEND_MODE" == "container" ]]; then
    docker logs "$BACKEND_CONTAINER" >&2
  else
    tail -n 40 "$BACKEND_LOG" >&2
  fi
  exit 1
fi

if [[ "$FRONTEND_MODE" == "container" ]]; then
  echo "Building frontend container..."
  docker build -t lgtm-frontend:local \
    "$FRONTEND_DIR"
  FRONTEND_ENV_ARGS=(--env "PORT=$FRONTEND_PORT")
  if [[ -n "${FRONTEND_ENV_FILE:-}" ]]; then
    FRONTEND_ENV_ARGS+=(--env-file "$FRONTEND_ENV_FILE")
  fi
  if [[ -n "${MONACO_VS_URL+x}" ]]; then
    FRONTEND_ENV_ARGS+=(--env "MONACO_VS_URL=$MONACO_VS_URL")
  fi
  if [[ -n "${BACKEND_URL+x}" ]]; then
    FRONTEND_ENV_ARGS+=(--env "BACKEND_URL=$BACKEND_URL")
  fi
  if [[ "$BACKEND_MODE" == "local" ]]; then
    FRONTEND_BACKEND_URL="http://host.docker.internal:$BACKEND_PORT"
    if [[ "$(uname -s)" == "Linux" ]]; then
      FRONTEND_ENV_ARGS+=(--add-host=host.docker.internal:host-gateway)
    fi
  else
    FRONTEND_BACKEND_URL="http://$BACKEND_CONTAINER:$BACKEND_PORT"
  fi
  docker run --detach \
    --name "$FRONTEND_CONTAINER" \
    --publish "$FRONTEND_PORT:$FRONTEND_PORT" \
    --network "$IDENTITY_NETWORK" \
    --env "BACKEND_URL=${BACKEND_URL:-$FRONTEND_BACKEND_URL}" \
    "${FRONTEND_ENV_ARGS[@]}" \
    --env "PORT=$FRONTEND_PORT" \
    lgtm-frontend:local >/dev/null
  STARTED_CONTAINERS+=("$FRONTEND_CONTAINER")
  docker logs --follow "$FRONTEND_CONTAINER" 2>&1 |
    prefix_stream "FE" "1;36" &
  PIDS+=("$!")
else
  echo "Starting frontend locally..."
  (
    cd "$FRONTEND_DIR"
    export BACKEND_URL="${BACKEND_URL:-http://localhost:$BACKEND_PORT}"
    exec npm run dev
  ) >"$FRONTEND_LOG" 2>&1 &
  PIDS+=("$!")
  tail -n +1 -F "$FRONTEND_LOG" > >(prefix_stream "FE" "1;36") 2>/dev/null &
  PIDS+=("$!")
fi

echo ""
echo "Frontend: http://localhost:$FRONTEND_PORT"
echo "Backend:  http://localhost:$BACKEND_PORT"
echo "IPFS:     ${IPFS_GATEWAY_URL:-http://localhost:$GATEWAY_PORT}"
echo "Grafana:  http://localhost:$GRAFANA_PORT (user: admin)"
echo "Press Ctrl+C to stop the stack."
print_log_headers

wait
