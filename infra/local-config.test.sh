#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$ROOT_DIR/infra/local-config.sh"
temporary="$(mktemp -d)"
mkdir "$temporary/infra" "$temporary/bin"
cleanup_frontend_fixture() {
  local directory
  rm -f "$temporary/bin/node" "$temporary/app/frontend/node_modules/geist/package.json" \
    "$temporary/app/frontend/node_modules/monaco-editor/min/vs/loader.js"
  for directory in "$temporary/app/frontend/node_modules/geist" \
      "$temporary/app/frontend/node_modules/monaco-editor/min/vs" \
      "$temporary/app/frontend/node_modules/monaco-editor/min" \
      "$temporary/app/frontend/node_modules/monaco-editor" \
      "$temporary/app/frontend/node_modules" "$temporary/app/frontend"; do
    if [[ -d "$directory" ]]; then rmdir "$directory"; fi
  done
}
trap 'cleanup_frontend_fixture; rm -f "$temporary/config" "$temporary/grafana-config" "$temporary/run-local-stack.sh" "$temporary/.env.google" "$temporary/.env.grafana" "$temporary/.env.local-stack" "$temporary/.env.local-stack.reset-pending" "$temporary/docker.log" "$temporary/docker.log.otel" "$temporary/backend.log" "$temporary/infra/local-config.sh" "$temporary/bin/docker" "$temporary/bin/curl" "$temporary/bin/em++" "$temporary/jdk/bin/java" "$temporary/jdk/bin/javac" "$temporary/app/backend/mvnw" "$temporary/app/backend/target/opentelemetry-javaagent.jar"; rmdir "$temporary/infra" "$temporary/bin" "$temporary/jdk/bin" "$temporary/jdk" "$temporary/app/backend/target" "$temporary/app/backend" "$temporary/app" "$temporary"' EXIT

unset DATABASE_PASSWORD KEYCLOAK_DATABASE_PASSWORD KEYCLOAK_CLIENT_SECRET KEYCLOAK_ADMIN_CLIENT_SECRET
unset GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET AUTH_GOOGLE_ENABLED
unset GRAFANA_ADMIN_PASSWORD OTEL_SERVICE_NAME OTEL_EXPORTER_OTLP_ENDPOINT OTEL_EXPORTER_OTLP_PROTOCOL OTEL_METRIC_EXPORT_INTERVAL OTEL_TRACES_SAMPLER JAVA_TOOL_OPTIONS
configure_grafana_password "$temporary/grafana-config"
grafana_password="$GRAFANA_ADMIN_PASSWORD"
[[ -n "$(find "$temporary/grafana-config" -perm 600 -print)" ]]
unset GRAFANA_ADMIN_PASSWORD
configure_grafana_password "$temporary/grafana-config"
[[ "$GRAFANA_ADMIN_PASSWORD" == "$grafana_password" ]]
export GRAFANA_ADMIN_PASSWORD=synthetic-override
configure_grafana_password "$temporary/grafana-config"
[[ "$GRAFANA_ADMIN_PASSWORD" == synthetic-override ]]
unset GRAFANA_ADMIN_PASSWORD
printf 'invalid\n' > "$temporary/grafana-config"
if configure_grafana_password "$temporary/grafana-config" 2>/dev/null; then
  echo "Expected invalid Grafana credentials to fail." >&2
  exit 1
fi

configure_local_environment "$temporary/config"
[[ "$AUTH_GOOGLE_ENABLED" == false ]]
[[ -n "$(find "$temporary/config" -perm 600 -print)" ]]
original="$DATABASE_PASSWORD"

unset DATABASE_PASSWORD KEYCLOAK_DATABASE_PASSWORD KEYCLOAK_CLIENT_SECRET KEYCLOAK_ADMIN_CLIENT_SECRET
unset GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET AUTH_GOOGLE_ENABLED
configure_local_environment "$temporary/config"
[[ "$DATABASE_PASSWORD" == "$original" && "$AUTH_GOOGLE_ENABLED" == false ]]

export GOOGLE_CLIENT_ID=synthetic-client-id GOOGLE_CLIENT_SECRET=synthetic-client-secret
configure_local_environment "$temporary/config"
[[ "$AUTH_GOOGLE_ENABLED" == true ]]

unset GOOGLE_CLIENT_SECRET
if configure_local_environment "$temporary/config" 2>/dev/null; then
  echo "Expected an incomplete Google configuration to fail." >&2
  exit 1
fi

printf 'invalid\n' > "$temporary/config"
if configure_local_environment "$temporary/config" 2>/dev/null; then
  echo "Expected invalid local credentials to fail." >&2
  exit 1
fi

cp "$ROOT_DIR/run-local-stack.sh" "$temporary/run-local-stack.sh"
if output="$(bash "$temporary/run-local-stack.sh" --check 2>&1)"; then
  echo "Expected a missing local configuration helper to fail." >&2
  exit 1
fi
[[ "$output" == *"local configuration helper"*"missing or unreadable"* ]]

cp "$ROOT_DIR/infra/local-config.sh" "$temporary/infra/local-config.sh"
printf '%s\n' '#!/usr/bin/env bash' 'exit 0' > "$temporary/bin/docker"
chmod +x "$temporary/bin/docker"
unset GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET AUTH_GOOGLE_ENABLED
output="$(PATH="$temporary/bin:$PATH" bash "$temporary/run-local-stack.sh" --check 2>&1)"
[[ "$output" == *"Check complete."* ]]

if output="$(PATH="$temporary/bin:$PATH" AUTH_GOOGLE_ENABLED=true bash "$temporary/run-local-stack.sh" --check 2>&1)"; then
  echo "Expected explicitly enabled Google sign-in without credentials to fail." >&2
  exit 1
fi
[[ "$output" == *"set both GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET"* ]]
if output="$(PATH="$temporary/bin:$PATH" GOOGLE_CLIENT_ID=synthetic-client-id bash "$temporary/run-local-stack.sh" --check 2>&1)"; then
  echo "Expected incomplete inherited Google credentials to fail." >&2
  exit 1
fi
[[ "$output" == *"set both GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET"* ]]
output="$(PATH="$temporary/bin:$PATH" GOOGLE_CLIENT_ID=synthetic-client-id GOOGLE_CLIENT_SECRET=synthetic-client-secret \
  bash "$temporary/run-local-stack.sh" --check 2>&1)"
[[ "$output" == *"Check complete."* ]]

printf "GOOGLE_CLIENT_ID='synthetic-client-id'\nGOOGLE_CLIENT_SECRET='   '\n" > "$temporary/.env.google"
if output="$(GOOGLE_CLIENT_SECRET=inherited bash "$temporary/run-local-stack.sh" --check 2>&1)"; then
  echo "Expected missing Google credentials in the file to fail." >&2
  exit 1
fi
[[ "$output" == *"set both GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET"* ]]

printf "GOOGLE_CLIENT_ID='\n" > "$temporary/.env.google"
if output="$(bash "$temporary/run-local-stack.sh" --check 2>&1)"; then
  echo "Expected a malformed Google credentials file to fail." >&2
  exit 1
fi
[[ "$output" == *"invalid shell syntax in Google credentials file"* ]]
output="$(PATH="$temporary/bin:$PATH" AUTH_GOOGLE_ENABLED=false bash "$temporary/run-local-stack.sh" --check 2>&1)"
[[ "$output" == *"Check complete."* ]]

printf "GOOGLE_CLIENT_ID='synthetic-client-id'\nGOOGLE_CLIENT_SECRET='synthetic-client-secret'\n" > "$temporary/.env.google"
printf '%s\n' '#!/usr/bin/env bash' \
  '[[ "$1" == info && "${GOOGLE_CLIENT_ID:-}" == synthetic-client-id && "${GOOGLE_CLIENT_SECRET:-}" == synthetic-client-secret && "${KEYCLOAK_PORT:-}" == "$EXPECTED_KEYCLOAK_PORT" && "${AUTH_KEYCLOAK_PUBLIC_URL:-}" == "$EXPECTED_KEYCLOAK_PUBLIC_URL" ]]' \
  > "$temporary/bin/docker"
chmod +x "$temporary/bin/docker"
unset KEYCLOAK_PORT AUTH_KEYCLOAK_PUBLIC_URL
output="$(PATH="$temporary/bin:$PATH" EXPECTED_KEYCLOAK_PORT=8082 \
  EXPECTED_KEYCLOAK_PUBLIC_URL=http://localhost:8082 bash "$temporary/run-local-stack.sh" --check 2>&1)"
[[ "$output" == *"Check complete."* && "$output" != *"Docker daemon is stopped."* ]]
[[ ! -e "$temporary/.env.local-stack" && ! -e "$temporary/.env.local-stack.reset-pending" && ! -e "$temporary/.env.grafana" ]]
output="$(PATH="$temporary/bin:$PATH" KEYCLOAK_PORT=18082 EXPECTED_KEYCLOAK_PORT=18082 \
  EXPECTED_KEYCLOAK_PUBLIC_URL=http://localhost:18082 bash "$temporary/run-local-stack.sh" --check 2>&1)"
[[ "$output" == *"Check complete."* && "$output" != *"Docker daemon is stopped."* ]]
output="$(PATH="$temporary/bin:$PATH" KEYCLOAK_PORT=18082 AUTH_KEYCLOAK_PUBLIC_URL=https://keycloak.example \
  EXPECTED_KEYCLOAK_PORT=18082 EXPECTED_KEYCLOAK_PUBLIC_URL=https://keycloak.example \
  bash "$temporary/run-local-stack.sh" --check 2>&1)"
[[ "$output" == *"Check complete."* && "$output" != *"Docker daemon is stopped."* ]]

mkdir -p "$temporary/app/frontend/node_modules"
printf '%s\n' '#!/usr/bin/env bash' '[[ "$1" == -p ]] && echo 26' > "$temporary/bin/node"
chmod +x "$temporary/bin/node"
output="$(PATH="$temporary/bin:$PATH" EXPECTED_KEYCLOAK_PORT=8082 \
  EXPECTED_KEYCLOAK_PUBLIC_URL=http://localhost:8082 bash "$temporary/run-local-stack.sh" --check 2>&1)"
[[ "$output" == *"Frontend: container"* && "$output" == *"Frontend dependencies are incomplete"* ]]
mkdir -p "$temporary/app/frontend/node_modules/geist" "$temporary/app/frontend/node_modules/monaco-editor/min/vs"
touch "$temporary/app/frontend/node_modules/geist/package.json" "$temporary/app/frontend/node_modules/monaco-editor/min/vs/loader.js"
output="$(PATH="$temporary/bin:$PATH" EXPECTED_KEYCLOAK_PORT=8082 \
  EXPECTED_KEYCLOAK_PUBLIC_URL=http://localhost:8082 bash "$temporary/run-local-stack.sh" --check 2>&1)"
[[ "$output" == *"Frontend: local"* ]]
cleanup_frontend_fixture

printf '%s\n' '#!/usr/bin/env bash' \
  'printf "%s\n" "$*" >> "$MOCK_DOCKER_LOG"' \
  'while [[ "$1" == compose && "${4:-}" == -f ]]; do set -- "$1" "$2" "$3" "${@:6}"; done' \
  'if [[ "$1" == info ]]; then' \
  '  if [[ "$MOCK_INTERRUPT_AT" == info ]]; then kill -s INT "$PPID"; fi' \
  '  exit 0' \
  'fi' \
  'if [[ "$1" == compose && "$4" == up ]]; then' \
  '  if [[ "$*" == *" compiler"* ]]; then touch "$COMPILER_JOB_DIR/.worker-ready"; fi' \
  '  if [[ "$*" == *" observability"* && "${MOCK_OBSERVABILITY_START_FAIL:-0}" == 1 ]]; then exit 1; fi' \
  '  if [[ "$MOCK_INTERRUPT_AT" == up ]]; then kill -s INT "$PPID"; fi' \
  '  exit 0' \
  'fi' \
  'if [[ "$1" == compose && "$4" == stop ]]; then exit "${MOCK_STOP_STATUS:-0}"; fi' \
  'if [[ "$1" == compose && "$4" == config ]]; then echo "name: test-project"; exit 0; fi' \
  'if [[ "$1" == compose && "$4" == rm ]]; then exit 0; fi' \
  'if [[ "$1" == volume && "$2" == ls ]]; then' \
  '  if [[ "${MOCK_VOLUMES:-0}" == 1 ]]; then' \
  '    case "$*" in *volume=postgres-data*) echo test-project_postgres-data ;; *volume=keycloak-db-data*) echo test-project_keycloak-db-data ;; esac' \
  '  fi' \
  '  exit 0' \
  'fi' \
  'if [[ "$1" == volume && "$2" == rm ]]; then exit "${MOCK_VOLUME_RM_STATUS:-0}"; fi' \
  'if [[ "$1" == compose && "$4" == ps ]]; then echo mock-container; exit 0; fi' \
  'if [[ "$1" == compose && "$4" == logs ]]; then exit 0; fi' \
  'if [[ "$1" == compose && "$4" == port ]]; then echo 127.0.0.1:8081; exit 0; fi' \
  'if [[ "$1" == inspect ]]; then echo "${MOCK_OBSERVABILITY_STATUS:-healthy}"; exit 0; fi' \
  'if [[ "$1" == container && "$2" == inspect ]]; then exit 1; fi' \
  'if [[ "$1" == create ]]; then printf "google-enabled=%s\n" "$AUTH_GOOGLE_ENABLED" >> "$MOCK_DOCKER_LOG"; for arg in "$@"; do case "$arg" in */backend-otel.env) cp "$arg" "$MOCK_DOCKER_LOG.otel" ;; esac; done; fi' \
  'if [[ "$1" == build || "$1" == create || "$1" == network || "$1" == rm ]]; then exit 0; fi' \
  'if [[ "$1" == start ]]; then kill -s INT "$PPID"; exit 0; fi' \
  'echo "Unexpected Docker command: $*" >&2; exit 1' > "$temporary/bin/docker"
chmod +x "$temporary/bin/docker"
printf '%s\n' '#!/usr/bin/env bash' \
  'if [[ "${MOCK_INTERRUPT_AT:-}" == local && "$*" == *"/api/auth/session"* ]]; then sleep 1; exit 1; fi' \
  'exit 0' > "$temporary/bin/curl"
chmod +x "$temporary/bin/curl"
unset AUTH_FRONTEND_URL AUTH_COOKIE_SECURE BACKEND_ENV_FILE

rm "$temporary/.env.google"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=start \
  bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted guest-only launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 && "$output" == *"starting in guest-only mode"* ]]
grep -Fx 'google-enabled=false' "$temporary/docker.log" >/dev/null
printf "GOOGLE_CLIENT_ID='synthetic-client-id'\nGOOGLE_CLIENT_SECRET='synthetic-client-secret'\n" > "$temporary/.env.google"
: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=start \
  AUTH_GOOGLE_ENABLED=false bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted guest-only launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 ]]
grep -Fx 'google-enabled=false' "$temporary/docker.log" >/dev/null

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=info \
  bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 ]]
if grep -F ' stop ' "$temporary/docker.log" >/dev/null; then
  echo "Compose services must not be stopped before startup begins." >&2
  exit 1
fi

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=up \
  bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 ]]
grep -F "stop ipfs postgres keycloak keycloak-db" "$temporary/docker.log" >/dev/null
if grep -E '(^| )(rm|down)( |$)' "$temporary/docker.log" >/dev/null; then
  echo "Interrupted startup must not remove Compose containers or volumes." >&2
  exit 1
fi

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=start \
  bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 ]]
grep -F "stop ipfs postgres keycloak keycloak-db" "$temporary/docker.log" >/dev/null
grep -F "up -d observability" "$temporary/docker.log" >/dev/null
grep -F "stop observability" "$temporary/docker.log" >/dev/null
grep -Fx 'rm -f lgtm-backend-local' "$temporary/docker.log" >/dev/null
grep '^create ' "$temporary/docker.log" | grep -F -- '--env AUTH_COOKIE_SECURE=false' >/dev/null
grep -Fx 'OTEL_EXPORTER_OTLP_ENDPOINT=http://observability:4318' "$temporary/docker.log.otel" >/dev/null
grep '^create ' "$temporary/docker.log" | grep -F -- '--entrypoint java' | grep -F -- '-javaagent:/app/opentelemetry-javaagent.jar -jar /app/app.jar' >/dev/null
if grep -E '^compose .* (rm|down)( |$)|^volume rm ' "$temporary/docker.log" >/dev/null; then
  echo "Shutdown must not remove Compose containers or volumes." >&2
  exit 1
fi

rm "$temporary/.env.grafana"
: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=start \
  MOCK_VOLUMES=1 bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 && -f "$temporary/.env.grafana" ]]
if grep -E '^compose .* rm |^volume rm ' "$temporary/docker.log" >/dev/null; then
  echo "Generating Grafana credentials must not reset application databases." >&2
  exit 1
fi

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=none \
  MOCK_OBSERVABILITY_STATUS=unhealthy bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an unhealthy observability container to stop startup." >&2
  exit 1
fi
[[ "$output" == *"Error: observability did not become ready."* ]]
grep -F "stop observability" "$temporary/docker.log" >/dev/null
if grep -F "up -d --build compiler" "$temporary/docker.log" >/dev/null; then
  echo "The compiler must not start when observability is unhealthy." >&2
  exit 1
fi

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=none \
  MOCK_OBSERVABILITY_START_FAIL=1 bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected observability startup failure to stop the launcher." >&2
  exit 1
fi
grep -F "stop observability" "$temporary/docker.log" >/dev/null

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=start \
  BACKEND_ENV_FILE=/synthetic.env JAVA_TOOL_OPTIONS=-Xmx512m OTEL_SERVICE_NAME=custom-service \
  bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 ]]
create_command="$(grep '^create ' "$temporary/docker.log")"
[[ "$create_command" == *'backend-otel.env'*'--env-file /synthetic.env'*'--env JAVA_TOOL_OPTIONS=-Xmx512m'*'--env OTEL_SERVICE_NAME'* ]]

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=start \
  AUTH_FRONTEND_URL=https://example.test bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 ]]
grep '^create ' "$temporary/docker.log" | grep -F -- '--env AUTH_COOKIE_SECURE=true' >/dev/null

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=start \
  AUTH_COOKIE_SECURE=true bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 ]]
create_command="$(grep '^create ' "$temporary/docker.log")"
[[ "$create_command" == *'--env AUTH_COOKIE_SECURE=false'*'--env AUTH_COOKIE_SECURE=true'* ]]

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=up \
  MOCK_STOP_STATUS=1 bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 && "$output" == *"Error: could not stop the Compose services."* ]]

rm "$temporary/.env.local-stack"
: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=up \
  MOCK_VOLUMES=1 MOCK_VOLUME_RM_STATUS=1 bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected a failed database reset to stop startup." >&2
  exit 1
fi
[[ -f "$temporary/.env.local-stack.reset-pending" ]]
if grep -F ' up -d ' "$temporary/docker.log" >/dev/null; then
  echo "The stack must not start after a failed database reset." >&2
  exit 1
fi

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" MOCK_DOCKER_LOG="$temporary/docker.log" MOCK_INTERRUPT_AT=up \
  MOCK_VOLUMES=1 bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted launcher to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 && "$output" == *"IPFS data is preserved"* ]]
[[ ! -e "$temporary/.env.local-stack.reset-pending" ]]
grep -Fx "compose -f $temporary/compose.yaml rm -sf keycloak postgres keycloak-db" "$temporary/docker.log" >/dev/null
grep -Fx 'volume rm test-project_postgres-data' "$temporary/docker.log" >/dev/null
grep -Fx 'volume rm test-project_keycloak-db-data' "$temporary/docker.log" >/dev/null
if grep -E '^volume rm .*ipfs|^compose .* down' "$temporary/docker.log" >/dev/null; then
  echo "Database reset must not remove IPFS data or the Compose project." >&2
  exit 1
fi

mkdir -p "$temporary/jdk/bin" "$temporary/app/backend"
printf '%s\n' '#!/usr/bin/env bash' 'echo "openjdk version \"25.0.1\"" >&2' > "$temporary/jdk/bin/java"
printf '%s\n' '#!/usr/bin/env bash' 'exit 0' > "$temporary/jdk/bin/javac"
printf '%s\n' '#!/usr/bin/env bash' 'exit 0' > "$temporary/bin/em++"
printf '%s\n' '#!/usr/bin/env bash' \
  'if [[ "${1:-}" == -q ]]; then mkdir -p target; : > target/opentelemetry-javaagent.jar; exit 0; fi' \
  'printf "%s\n" "$DATABASE_URL" "$IPFS_API_URL" "$AUTH_KEYCLOAK_INTERNAL_URL" "$SERVER_ADDRESS" "$AUTH_COOKIE_SECURE" "$OTEL_EXPORTER_OTLP_ENDPOINT" "$OTEL_SERVICE_NAME" "${JAVA_TOOL_OPTIONS:-}" "$*" > "$MOCK_BACKEND_LOG"' \
  'kill -s INT "$PPID"' \
  'sleep 2' > "$temporary/app/backend/mvnw"
chmod +x "$temporary/jdk/bin/java" "$temporary/jdk/bin/javac" "$temporary/bin/em++" "$temporary/app/backend/mvnw"
: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" JAVA_HOME="$temporary/jdk" MOCK_DOCKER_LOG="$temporary/docker.log" \
  MOCK_BACKEND_LOG="$temporary/backend.log" MOCK_INTERRUPT_AT=local IPFS_API_PORT=15001 DATABASE_PORT=15432 \
  KEYCLOAK_PORT=18082 bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted local backend to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 && "$output" == *"Backend:  local"* ]]
grep -Fx 'jdbc:postgresql://127.0.0.1:15432/lgtm' "$temporary/backend.log" >/dev/null
grep -Fx 'http://127.0.0.1:15001' "$temporary/backend.log" >/dev/null
grep -Fx 'http://127.0.0.1:18082' "$temporary/backend.log" >/dev/null
grep -Fx '0.0.0.0' "$temporary/backend.log" >/dev/null
grep -Fx 'false' "$temporary/backend.log" >/dev/null
grep -Fx 'http://127.0.0.1:4318' "$temporary/backend.log" >/dev/null
grep -Fx 'lgtm-backend' "$temporary/backend.log" >/dev/null
grep -F -- "-Dspring-boot.run.agents=$temporary/app/backend/target/opentelemetry-javaagent.jar" "$temporary/backend.log" >/dev/null
grep -F "up -d ipfs postgres keycloak" "$temporary/docker.log" >/dev/null
grep -F "stop observability" "$temporary/docker.log" >/dev/null
grep -F "stop ipfs postgres keycloak keycloak-db" "$temporary/docker.log" >/dev/null
if grep -E '^build .*lgtm-backend|^network connect' "$temporary/docker.log" >/dev/null; then
  echo "Local backend must not be built as or attached as a container." >&2
  exit 1
fi

: > "$temporary/docker.log"
if output="$(PATH="$temporary/bin:$PATH" JAVA_HOME="$temporary/jdk" MOCK_DOCKER_LOG="$temporary/docker.log" \
  MOCK_BACKEND_LOG="$temporary/backend.log" MOCK_INTERRUPT_AT=local \
  DATABASE_URL=jdbc:postgresql://127.0.0.1:25432/custom IPFS_API_URL=http://127.0.0.1:25001 \
  AUTH_KEYCLOAK_INTERNAL_URL=http://127.0.0.1:28082 SERVER_ADDRESS=127.0.0.1 AUTH_COOKIE_SECURE=true \
  OTEL_PORT=14318 JAVA_TOOL_OPTIONS=-Xmx512m \
  bash "$temporary/run-local-stack.sh" 2>&1)"; then
  echo "Expected an interrupted local backend to exit nonzero." >&2
  exit 1
else
  status=$?
fi
[[ "$status" == 130 ]]
grep -Fx 'jdbc:postgresql://127.0.0.1:25432/custom' "$temporary/backend.log" >/dev/null
grep -Fx 'http://127.0.0.1:25001' "$temporary/backend.log" >/dev/null
grep -Fx 'http://127.0.0.1:28082' "$temporary/backend.log" >/dev/null
grep -Fx '127.0.0.1' "$temporary/backend.log" >/dev/null
grep -Fx 'true' "$temporary/backend.log" >/dev/null
grep -Fx 'http://127.0.0.1:14318' "$temporary/backend.log" >/dev/null
grep -Fx -- '-Xmx512m' "$temporary/backend.log" >/dev/null

output="$(PATH="$temporary/bin:$PATH" JAVA_HOME="$temporary/jdk" MOCK_DOCKER_LOG="$temporary/docker.log" \
  MOCK_INTERRUPT_AT=none BACKEND_ENV_FILE=/synthetic.env bash "$temporary/run-local-stack.sh" --check 2>&1)"
[[ "$output" == *"Backend:  container"* && "$output" == *"BACKEND_ENV_FILE requires the container backend"* ]]

echo "Local configuration tests passed."
