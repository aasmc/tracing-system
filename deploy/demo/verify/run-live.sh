#!/bin/bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "usage: $0 EVIDENCE_DIRECTORY" >&2
    exit 2
fi

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
cd "$ROOT"
export COMPOSE_DISABLE_ENV_FILE=1
export COMPOSE_PROJECT_NAME=tcs-phase7-live

for name in POSTGRES_PASSWORD TC_MIGRATOR_PASSWORD TC_INGESTER_PASSWORD TC_QUERY_PASSWORD \
    KEYCLOAK_ADMIN_PASSWORD DEMO_USER_PASSWORD NOACCESS_USER_PASSWORD; do
    if [[ -z "${!name:-}" ]]; then
        value=$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')
        export "$name=$value"
    fi
done

cleanup() {
    status=$?
    trap - EXIT INT TERM
    docker compose --profile verify unpause postgres >/dev/null 2>&1 || true
    docker compose --profile verify down -v --remove-orphans >/dev/null 2>&1 || true
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

python3 deploy/demo/verify/live_smoke.py "$1"
