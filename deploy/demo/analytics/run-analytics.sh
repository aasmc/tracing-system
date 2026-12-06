#!/bin/bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "usage: $0 EVIDENCE_DIRECTORY" >&2
    exit 2
fi

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
cd "$ROOT"
export COMPOSE_DISABLE_ENV_FILE=1
export COMPOSE_PROJECT_NAME="tcs-a9-analytics-$(date +%s)-$$"
export A9_EVIDENCE=$(python3 -c 'from pathlib import Path; import sys; print(Path(sys.argv[1]).resolve())' "$1")

for name in POSTGRES_PASSWORD TC_MIGRATOR_PASSWORD TC_INGESTER_PASSWORD TC_QUERY_PASSWORD \
    KEYCLOAK_ADMIN_PASSWORD DEMO_USER_PASSWORD NOACCESS_USER_PASSWORD ADMIN_USER_PASSWORD; do
    if [[ -z "${!name:-}" ]]; then
        value=$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')
        export "$name=$value"
    fi
done

read -r A9_UI_PORT A9_QUERY_PORT A9_KEYCLOAK_PORT < <(python3 - <<'PY'
import socket
sockets = [socket.socket() for _ in range(3)]
try:
    for item in sockets:
        item.bind(("127.0.0.1", 0))
    print(*(item.getsockname()[1] for item in sockets))
finally:
    for item in sockets:
        item.close()
PY
)
export A9_UI_PORT A9_QUERY_PORT A9_KEYCLOAK_PORT

compose() {
    docker compose -f docker-compose.yml -f deploy/demo/analytics/docker-compose.analytics.yml "$@"
}

cleanup() {
    status=$?
    trap - EXIT INT TERM
    mkdir -p "$A9_EVIDENCE"
    compose logs --no-color >"$A9_EVIDENCE/final-compose.log" 2>&1 || true
    compose down -v --remove-orphans >"$A9_EVIDENCE/cleanup-down.log" 2>&1 || true
    {
        echo "project=$COMPOSE_PROJECT_NAME"
        echo -n "containers="
        docker ps -aq --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" | wc -l | tr -d ' '
        echo -n "volumes="
        docker volume ls -q --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" | wc -l | tr -d ' '
        echo -n "networks="
        docker network ls -q --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" | wc -l | tr -d ' '
    } >"$A9_EVIDENCE/cleanup.txt"
    cat "$A9_EVIDENCE/cleanup.txt"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

PYTHONPATH="$ROOT/deploy/demo/verify" python3 -B deploy/demo/analytics/analytics_demo.py "$A9_EVIDENCE"
