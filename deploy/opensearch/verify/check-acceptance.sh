#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)
cd "$ROOT"

if [[ $# -gt 1 ]]; then
    echo "usage: $0 [EVIDENCE_DIRECTORY]" >&2
    exit 2
fi
EVIDENCE=${1:-/tmp/tcs-os-mvp-acceptance-$(date +%s)-$$}
mkdir -p "$EVIDENCE"
EVIDENCE=$(python3 -c 'from pathlib import Path; import sys; print(Path(sys.argv[1]).resolve())' "$EVIDENCE")

for name in KEYCLOAK_ADMIN_PASSWORD DEMO_USER_PASSWORD NOACCESS_USER_PASSWORD ADMIN_USER_PASSWORD; do
    if [[ -z "${!name:-}" ]]; then
        value=$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')
        export "$name=$value"
    fi
done

START_PROJECT="tcs-os-interactive-$(date +%s)-$$"
START_ACTIVE=0

COMPOSE_ENV_FILES=(--env-file .env)
if [[ -f .env.local ]]; then
    COMPOSE_ENV_FILES+=(--env-file .env.local)
fi
compose() {
    docker compose "${COMPOSE_ENV_FILES[@]}" "$@"
}

run() {
    local name=$1
    shift
    printf '\n[%s] %s\n' "$name" "$*" | tee -a "$EVIDENCE/commands.log"
    "$@" >"$EVIDENCE/$name.log" 2>&1 || {
        status=$?
        tail -n 100 "$EVIDENCE/$name.log" >&2 || true
        return "$status"
    }
    tail -n 20 "$EVIDENCE/$name.log"
}

cleanup() {
    status=$?
    trap - EXIT INT TERM
    if ((status != 0 && START_ACTIVE == 1)); then
        COMPOSE_PROJECT_NAME="$START_PROJECT" compose --profile verify down -v --remove-orphans \
            >"$EVIDENCE/failed-start-cleanup.log" 2>&1 || true
    fi
    if ((status == 0 && START_ACTIVE == 1)); then
        printf 'interactive_project=%s\ninteractive_evidence=%s\n' "$START_PROJECT" "$EVIDENCE" \
            | tee "$EVIDENCE/interactive.txt"
        COMPOSE_PROJECT_NAME="$START_PROJECT" compose ps >"$EVIDENCE/interactive-ps.log" 2>&1 || true
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

run 01-maven-verify mvn -f tcs-v2/pom.xml verify
run 02-ui-npm-ci npm --prefix tcs-v2/tc-ui ci
run 03-ui-unit npm --prefix tcs-v2/tc-ui test
run 04-ui-typecheck npm --prefix tcs-v2/tc-ui run typecheck
run 05-ui-build npm --prefix tcs-v2/tc-ui run build
run 06-compose-contract python3 -B deploy/demo/verify/test_compose_contract.py
run 07-a9-contract python3 -B deploy/demo/verify/test_a9_contract.py
run 08-live-evidence-contract python3 -B deploy/demo/verify/test_live_evidence.py

# Каждый isolated runner использует собственный новый Compose project и сам удаляет только свои resources.
run 09-live deploy/demo/verify/run-live.sh "$EVIDENCE/live"
run 10-analytics deploy/demo/analytics/run-analytics.sh "$EVIDENCE/analytics"
run 11-ordinary-retention deploy/demo/retention/run-retention.sh "$EVIDENCE/ordinary-retention"
run 12-important-retention deploy/demo/retention/run-important-retention.sh "$EVIDENCE/important-retention"

# Интерактивный стек запускается последним: успешная приёмка оставляет именно его, failure удаляет только этот project.
export COMPOSE_PROJECT_NAME="$START_PROJECT"
START_ACTIVE=1
run 13-start-demo ./start-demo.sh
run 14-workflow compose --profile verify run --rm --no-deps verifier workflow

read -r L09_SESSION_ID L09_TRACE_IDS L09_OTP_TRACE_ID L09_OTP_SPAN_ID < <(
    python3 - "$EVIDENCE/14-workflow.log" <<'PY'
import json
import sys
with open(sys.argv[1], encoding="utf-8") as stream:
    result = json.loads(stream.read().strip().splitlines()[-1])
print(result["session_id"], ",".join(result["trace_ids"]), result["otp_trace_id"], result["otp_span_id"])
PY
)
export L09_SESSION_ID L09_TRACE_IDS L09_OTP_TRACE_ID L09_OTP_SPAN_ID
export PLAYWRIGHT_OUTPUT_DIR="$EVIDENCE/interactive-playwright"
export PLAYWRIGHT_JSON_OUTPUT="$EVIDENCE/interactive-playwright.json"
run 15-browser-install npx --prefix opentelemetry-demo/ui-e2e playwright install chromium
run 16-interactive-browser npm --prefix opentelemetry-demo/ui-e2e test -- '/journey\.spec\.ts$'

bash -n start-demo.sh deploy/opensearch/verify/check-acceptance.sh
printf '\nOpenSearch MVP acceptance: PASS\n'
