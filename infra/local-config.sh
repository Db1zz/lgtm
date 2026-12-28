#!/usr/bin/env bash

load_google_credentials() {
  local config_file="$1"
  case "${AUTH_GOOGLE_ENABLED:-}" in
    false) unset GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET; return ;;
    true|"") ;;
    *) echo "Error: AUTH_GOOGLE_ENABLED must be true or false." >&2; return 1 ;;
  esac

  if [[ ! -e "$config_file" && ! -L "$config_file" ]]; then
    if [[ "${GOOGLE_CLIENT_ID:-}" == *[![:space:]]* && "${GOOGLE_CLIENT_SECRET:-}" == *[![:space:]]* ]]; then
      export GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET
      return
    fi
    if [[ -z "${GOOGLE_CLIENT_ID:-}" && -z "${GOOGLE_CLIENT_SECRET:-}" && "${AUTH_GOOGLE_ENABLED:-}" != true ]]; then
      return
    fi
    echo "Error: set both GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET, or neither." >&2
    return 1
  fi
  if [[ ! -f "$config_file" || ! -r "$config_file" ]]; then
    echo "Error: Google credentials file $config_file is unreadable or is not a regular file." >&2
    return 1
  fi
  if ! bash -n "$config_file" 2>/dev/null; then
    echo "Error: invalid shell syntax in Google credentials file $config_file." >&2
    return 1
  fi

  unset GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET
  if ! source "$config_file"; then
    echo "Error: could not load Google credentials from $config_file." >&2
    return 1
  fi
  if [[ "${GOOGLE_CLIENT_ID:-}" != *[![:space:]]* || "${GOOGLE_CLIENT_SECRET:-}" != *[![:space:]]* ]]; then
    echo "Error: set both GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET in $config_file." >&2
    return 1
  fi
  export GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET
}

configure_grafana_password() {
  local config_file="$1"
  local temporary password stored

  if [[ -n "${GRAFANA_ADMIN_PASSWORD:-}" ]]; then
    export GRAFANA_ADMIN_PASSWORD
    return
  fi
  if [[ -L "$config_file" || ( -e "$config_file" && ! -f "$config_file" ) ]]; then
    echo "Error: Grafana credential file must be a regular file, not a symlink." >&2
    return 1
  fi
  if [[ ! -e "$config_file" ]]; then
    if ! command -v openssl >/dev/null 2>&1; then
      echo "Error: OpenSSL is required to generate the Grafana password." >&2
      return 1
    fi
    temporary="$(mktemp "${config_file}.XXXXXX")"
    chmod 600 "$temporary"
    if ! password="$(openssl rand -hex 32)" ||
       ! printf 'GRAFANA_ADMIN_PASSWORD=%s\n' "$password" > "$temporary"; then
      rm -f "$temporary"
      echo "Error: could not generate the Grafana password." >&2
      return 1
    fi
    if ! ln "$temporary" "$config_file" 2>/dev/null && [[ ! -f "$config_file" ]]; then
      rm -f "$temporary"
      echo "Error: could not save the Grafana password." >&2
      return 1
    fi
    rm -f "$temporary"
  fi
  if [[ ! -f "$config_file" || -L "$config_file" ]]; then
    echo "Error: Grafana credential file must be a regular file, not a symlink." >&2
    return 1
  fi
  chmod 600 "$config_file"
  stored="$(< "$config_file")"
  if [[ ! "$stored" =~ ^GRAFANA_ADMIN_PASSWORD=[0-9a-f]{64}$ ]]; then
    echo "Error: invalid Grafana credential file; restore it from backup." >&2
    return 1
  fi
  export GRAFANA_ADMIN_PASSWORD="${stored#*=}"
}

reset_local_databases() {
  local compose_file="$1"
  local project volume logical_name volumes
  project="$(docker compose -f "$compose_file" config | sed -n 's/^name: //p')"
  if [[ ! "$project" =~ ^[a-z0-9][a-z0-9_-]*$ ]]; then
    echo "Error: could not determine the Compose project for local database reset." >&2
    return 1
  fi

  volumes=()
  for logical_name in postgres-data keycloak-db-data; do
    volume="$(docker volume ls -q \
      --filter "label=com.docker.compose.project=$project" \
      --filter "label=com.docker.compose.volume=$logical_name")"
    if [[ "$volume" == *$'\n'* ]]; then
      echo "Error: multiple volumes match $logical_name in Compose project $project." >&2
      return 1
    fi
    if [[ -n "$volume" ]]; then
      volumes+=("$volume")
    fi
  done
  if [[ ${#volumes[@]} -eq 0 ]]; then
    return
  fi

  echo "Local credentials were regenerated; resetting the application and Keycloak databases."
  echo "Local accounts and snippet history will be lost; IPFS data is preserved."
  docker compose -f "$compose_file" rm -sf keycloak postgres keycloak-db
  for volume in "${volumes[@]}"; do
    docker volume rm "$volume"
  done
}

configure_local_environment() {
  local config_file="$1"
  local temporary name value database keycloak_db client admin
  local database_seen=false keycloak_db_seen=false client_seen=false admin_seen=false

  if [[ ! -e "$config_file" ]]; then
    if ! command -v openssl >/dev/null 2>&1; then
      echo "Error: OpenSSL is required to generate local credentials." >&2
      return 1
    fi
    temporary="$(mktemp "${config_file}.XXXXXX")"
    chmod 600 "$temporary"
    if ! database="$(openssl rand -hex 32)" ||
       ! keycloak_db="$(openssl rand -hex 32)" ||
       ! client="$(openssl rand -hex 32)" ||
       ! admin="$(openssl rand -hex 32)"; then
      rm -f "$temporary"
      echo "Error: could not generate local credentials." >&2
      return 1
    fi
    if ! {
      printf 'DATABASE_PASSWORD=%s\n' "$database"
      printf 'KEYCLOAK_DATABASE_PASSWORD=%s\n' "$keycloak_db"
      printf 'KEYCLOAK_CLIENT_SECRET=%s\n' "$client"
      printf 'KEYCLOAK_ADMIN_CLIENT_SECRET=%s\n' "$admin"
    } > "$temporary"; then
      rm -f "$temporary"
      echo "Error: could not generate local credentials." >&2
      return 1
    fi
    if ! ln "$temporary" "$config_file" 2>/dev/null && [[ ! -f "$config_file" ]]; then
      rm -f "$temporary"
      echo "Error: could not save local credentials." >&2
      return 1
    fi
    rm -f "$temporary"
  fi

  if [[ ! -f "$config_file" || -L "$config_file" ]]; then
    echo "Error: local credential file must be a regular file, not a symlink." >&2
    return 1
  fi
  chmod 600 "$config_file"
  while IFS='=' read -r name value || [[ -n "$name" ]]; do
    if [[ ! "$value" =~ ^[0-9a-f]{64}$ ]]; then
      echo "Error: invalid local credential file; restore it from backup." >&2
      return 1
    fi
    case "$name" in
      DATABASE_PASSWORD)
        if [[ "$database_seen" == true ]]; then echo "Error: duplicate local credential key." >&2; return 1; fi
        export DATABASE_PASSWORD="${DATABASE_PASSWORD:-$value}"
        database_seen=true ;;
      KEYCLOAK_DATABASE_PASSWORD)
        if [[ "$keycloak_db_seen" == true ]]; then echo "Error: duplicate local credential key." >&2; return 1; fi
        export KEYCLOAK_DATABASE_PASSWORD="${KEYCLOAK_DATABASE_PASSWORD:-$value}"
        keycloak_db_seen=true ;;
      KEYCLOAK_CLIENT_SECRET)
        if [[ "$client_seen" == true ]]; then echo "Error: duplicate local credential key." >&2; return 1; fi
        export KEYCLOAK_CLIENT_SECRET="${KEYCLOAK_CLIENT_SECRET:-$value}"
        client_seen=true ;;
      KEYCLOAK_ADMIN_CLIENT_SECRET)
        if [[ "$admin_seen" == true ]]; then echo "Error: duplicate local credential key." >&2; return 1; fi
        export KEYCLOAK_ADMIN_CLIENT_SECRET="${KEYCLOAK_ADMIN_CLIENT_SECRET:-$value}"
        admin_seen=true ;;
      *) echo "Error: unexpected key in local credential file." >&2; return 1 ;;
    esac
  done < "$config_file"
  if [[ "$database_seen" != true || "$keycloak_db_seen" != true || "$client_seen" != true || "$admin_seen" != true ]]; then
    echo "Error: local credential file is incomplete; restore it from backup." >&2
    return 1
  fi

  if [[ -n "${GOOGLE_CLIENT_ID:-}" && -n "${GOOGLE_CLIENT_SECRET:-}" ]]; then
    export AUTH_GOOGLE_ENABLED=true
  elif [[ -z "${GOOGLE_CLIENT_ID:-}" && -z "${GOOGLE_CLIENT_SECRET:-}" ]]; then
    export GOOGLE_CLIENT_ID=not-configured GOOGLE_CLIENT_SECRET=not-configured AUTH_GOOGLE_ENABLED=false
    echo "Google sign-in is not configured; starting in guest-only mode."
  else
    echo "Error: set both GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET, or neither." >&2
    return 1
  fi
}
