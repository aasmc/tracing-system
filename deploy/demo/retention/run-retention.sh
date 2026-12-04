#!/bin/bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
    echo "usage: $0 EVIDENCE_DIRECTORY" >&2
    exit 2
fi

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
cd "$ROOT"
export COMPOSE_DISABLE_ENV_FILE=1
export COMPOSE_PROJECT_NAME="tcs-retention-$(date +%s)-$$"
export RETENTION_EVIDENCE=$(python3 -c 'from pathlib import Path; import sys; print(Path(sys.argv[1]).resolve())' "$1")
python3 -c 'from pathlib import Path; import sys; Path(sys.argv[1]).mkdir(parents=True, exist_ok=False)' "$RETENTION_EVIDENCE"

for name in POSTGRES_PASSWORD TC_MIGRATOR_PASSWORD TC_INGESTER_PASSWORD TC_QUERY_PASSWORD \
    KEYCLOAK_ADMIN_PASSWORD DEMO_USER_PASSWORD NOACCESS_USER_PASSWORD; do
    if [[ -z "${!name:-}" ]]; then
        value=$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')
        export "$name=$value"
    fi
done

compose() {
    docker compose -f docker-compose.yml -f deploy/demo/retention/docker-compose.retention.yml "$@"
}

cleanup() {
    status=$?
    trap - EXIT INT TERM
    compose logs --no-color >"$RETENTION_EVIDENCE/final-compose.log" 2>&1 || true
    compose down -v --remove-orphans >"$RETENTION_EVIDENCE/cleanup-down.log" 2>&1 || true
    {
        echo "project=$COMPOSE_PROJECT_NAME"
        echo -n "containers="
        docker ps -aq --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" | wc -l | tr -d ' '
        echo -n "volumes="
        docker volume ls -q --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" | wc -l | tr -d ' '
        echo -n "networks="
        docker network ls -q --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" | wc -l | tr -d ' '
    } >"$RETENTION_EVIDENCE/cleanup.txt"
    cat "$RETENTION_EVIDENCE/cleanup.txt"
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

python3 -B deploy/demo/retention/retention_drill.py "$RETENTION_EVIDENCE"
