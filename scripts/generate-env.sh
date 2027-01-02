#!/usr/bin/env bash
set -euo pipefail

env_file="$(cd "$(dirname "$0")/.." && pwd)/.env"
secret_names=(POSTGRES_ADMIN_PASSWORD SCHEDULE_OWNER_PASSWORD SCHEDULE_RUNTIME_PASSWORD
    STOP_EVENTS_OWNER_PASSWORD STOP_EVENTS_RUNTIME_PASSWORD REDIS_ADMIN_PASSWORD
    REDIS_INGESTION_PASSWORD REDIS_STOP_EVENTS_PASSWORD REDIS_LIVE_VEHICLES_PASSWORD
    SCHEDULE_GRPC_TOKEN STOP_EVENTS_GRPC_TOKEN LIVE_VEHICLES_GRPC_TOKEN PREDICTION_GRPC_TOKEN
    JOURNEY_PLANNER_GRPC_TOKEN)

secret() {
    head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n'
}

print_secrets() {
    local name value
    for name in "$@"; do
        value="$(secret)"
        printf '%s=%s\n' "$name" "$value"
    done
}

is_set() {
    grep -Eq "^[[:space:]]*(export[[:space:]]+)?$1[[:space:]]*[=:][[:space:]]*[^[:space:]]" "$env_file"
}

add_missing_secrets() {
    local name additions missing=()
    for name in "${secret_names[@]}"; do
        is_set "$name" || missing+=("$name")
    done
    if [[ ${#missing[@]} -eq 0 ]]; then
        return
    fi
    additions="$(print_secrets "${missing[@]}")"
    if [[ -n "$(tail -c 1 "$env_file")" ]]; then
        additions=$'\n'"$additions"
    fi
    printf '%s\n' "$additions" >> "$env_file"
    echo "Added missing secrets to .env: ${missing[*]}"
}

create_file() {
    umask 077
    temporary="$(mktemp "$env_file.XXXXXX")"
    trap 'rm -f "$temporary"' EXIT
    {
        echo "PUBLIC_API_HOST_PORT=8080"
        echo "PUBLIC_API_PROFILE=local"
        echo "PUBLIC_API_ALLOWED_ORIGINS=http://localhost:5173,http://127.0.0.1:5173,http://localhost:4173,http://127.0.0.1:4173"
        print_secrets "${secret_names[@]}"
    } > "$temporary"
    mv "$temporary" "$env_file"
    trap - EXIT
}

if [[ -e "$env_file" ]]; then
    add_missing_secrets
else
    create_file
fi
