#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
cd "$ROOT"

COMPOSE_ENV_FILES=(--env-file .env)
if [[ -f .env.local ]]; then
    COMPOSE_ENV_FILES+=(--env-file .env.local)
fi

compose() {
    docker compose "${COMPOSE_ENV_FILES[@]}" "$@"
}

SERVICES=(
    opensearch kafka keycloak ingester query-api
    account-service audit-service idp-service tc-ui load-generator
)
JOBS=(kafka-init migrator keycloak-init)

fail() {
    printf '\nОшибка: %s\n' "$1" >&2
    compose ps -a || true
    printf '\nДля диагностики: docker compose logs --no-color SERVICE_NAME\n' >&2
    exit 1
}

command -v docker >/dev/null 2>&1 || fail "Docker не найден"
docker compose version >/dev/null 2>&1 || fail "Docker Compose plugin не найден"
docker info >/dev/null 2>&1 || fail "Docker daemon недоступен"

if [[ -f .env.local ]]; then
    printf 'Использую локальные переопределения из .env.local.\n'
else
    printf 'Использую демонстрационную конфигурацию из .env.\n'
fi

printf '\nСобираю образы и запускаю весь стек. Нагрузка стартует автоматически.\n'
compose --profile verify build verifier
compose up --build -d "${SERVICES[@]}"

printf '\nОжидаю успешные одноразовые задания и healthy-статус всех сервисов…\n'
deadline=$((SECONDS + 900))
while ((SECONDS < deadline)); do
    ready=1

    for job in "${JOBS[@]}"; do
        container=$(compose ps -aq "$job" 2>/dev/null || true)
        if [[ -z "$container" ]]; then
            ready=0
            continue
        fi
        state=$(docker inspect --format '{{.State.Status}}' "$container")
        exit_code=$(docker inspect --format '{{.State.ExitCode}}' "$container")
        if [[ "$state" == exited && "$exit_code" != 0 ]]; then
            compose logs --no-color "$job" >&2 || true
            fail "Задание $job завершилось с кодом $exit_code"
        fi
        if [[ "$state" != exited || "$exit_code" != 0 ]]; then
            ready=0
        fi
    done

    for service in "${SERVICES[@]}"; do
        container=$(compose ps -q "$service" 2>/dev/null || true)
        if [[ -z "$container" ]]; then
            ready=0
            continue
        fi
        status=$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$container")
        if [[ "$status" == unhealthy || "$status" == dead ]]; then
            compose logs --tail=80 --no-color "$service" >&2 || true
            fail "Сервис $service имеет статус $status"
        fi
        if [[ "$status" != healthy ]]; then
            ready=0
        fi
        if [[ "$service" == load-generator ]]; then
            running=$(docker inspect --format '{{.State.Running}}' "$container")
            if [[ "$running" != true ]]; then
                compose logs --no-color load-generator >&2 || true
                fail "Генератор нагрузки завершил работу"
            fi
        fi
    done

    if ((ready == 1)); then
        break
    fi
    sleep 5
done

if ((SECONDS >= deadline)); then
    fail "Превышено 15 минут ожидания готовности"
fi

printf 'Стек healthy. Ожидаю первую завершённую бизнес-операцию…\n'
load_deadline=$((SECONDS + 120))
while ((SECONDS < load_deadline)); do
    load_logs=$(compose logs --no-color load-generator 2>/dev/null || true)
    if [[ "$load_logs" == *'"event": "operation_finished"'* ]]; then
        break
    fi
    sleep 2
done
if [[ "$load_logs" != *'"event": "operation_finished"'* ]]; then
    fail "Генератор не завершил ни одной бизнес-операции за 2 минуты"
fi

printf 'Создаю одну реальную ошибку downstream и восстанавливаю audit…\n'
compose stop audit-service
probe_ok=0
if probe=$(compose --profile verify run --rm --no-deps verifier error-probe); then
    probe_ok=1
    printf '%s\n' "$probe"
fi
compose start audit-service
if ((probe_ok == 0)); then
    fail "Не удалось получить ожидаемую ошибку 502/504 от IdP"
fi
audit_deadline=$((SECONDS + 90))
while ((SECONDS < audit_deadline)); do
    audit_container=$(compose ps -q audit-service)
    audit_status=$(docker inspect --format '{{.State.Health.Status}}' "$audit_container")
    if [[ "$audit_status" == healthy ]]; then
        break
    fi
    sleep 2
done
if [[ "$audit_status" != healthy ]]; then
    fail "audit-service не восстановился после ошибки"
fi

printf 'Инициализирую настройки демо…\n'
compose up --build -d demo-settings-init
settings_deadline=$((SECONDS + 240))
while ((SECONDS < settings_deadline)); do
    settings_container=$(compose ps -aq demo-settings-init)
    settings_state=$(docker inspect --format '{{.State.Status}}' "$settings_container")
    settings_exit=$(docker inspect --format '{{.State.ExitCode}}' "$settings_container")
    if [[ "$settings_state" == exited && "$settings_exit" == 0 ]]; then
        break
    fi
    if [[ "$settings_state" == exited && "$settings_exit" != 0 ]]; then
        compose logs --no-color demo-settings-init >&2 || true
        fail "Задание demo-settings-init завершилось с кодом $settings_exit"
    fi
    sleep 3
done
if ((SECONDS >= settings_deadline)); then
    fail "demo-settings-init не завершился за 4 минуты"
fi

printf 'Жду проекцию операций и ненулевую аналитику/важные данные…\n'
readiness_deadline=$((SECONDS + 600))
while ((SECONDS < readiness_deadline)); do
    if readiness=$(compose --profile verify run --rm --no-deps verifier demo-readiness 2>/dev/null); then
        printf '%s\n' "$readiness"
        break
    fi
    sleep 5
done
if ((SECONDS >= readiness_deadline)); then
    fail "Аналитика и важные данные не стали готовы за 10 минут"
fi

printf '\nДемо запущено и продолжает работу.\n\n'
printf 'UI:                 http://localhost:8080\n'
printf 'Дашборд:            http://localhost:8080/\n'
printf 'Важное:             http://localhost:8080/important\n'
printf 'Настройки (admin):  http://localhost:8080/settings\n'
printf 'Пользователь:       demo/demo (или DEMO_USER_PASSWORD из .env.local)\n'
printf 'Администратор:      admin/admin (или ADMIN_USER_PASSWORD из .env.local)\n'
printf 'Прямой трейс:       http://localhost:8080/traces/<traceId>\n'
printf 'Прямая операция:    /operations/idp.login?key=idp.auth_session_id&value=<sessionId>\n'
printf 'Бизнес-API IdP:     http://localhost:8082\n'
printf 'Query API:          http://localhost:8081\n'
printf 'Keycloak:           http://localhost:9080\n\n'
printf 'Наблюдать нагрузку: docker compose logs -f --no-color load-generator\n'
printf 'Остановить нагрузку: docker compose stop load-generator\n'
printf 'Остановить стек:     docker compose down\n'
printf 'Удалить и данные:    docker compose down -v\n\n'
compose ps
