#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
cd "$ROOT"

SERVICES=(
    postgres kafka keycloak ingester query-api
    account-service audit-service idp-service tc-ui load-generator
)
JOBS=(kafka-init migrator keycloak-init)

fail() {
    printf '\nОшибка: %s\n' "$1" >&2
    docker compose ps -a || true
    printf '\nДля диагностики: docker compose logs --no-color SERVICE_NAME\n' >&2
    exit 1
}

command -v docker >/dev/null 2>&1 || fail "Docker не найден"
docker compose version >/dev/null 2>&1 || fail "Docker Compose plugin не найден"
docker info >/dev/null 2>&1 || fail "Docker daemon недоступен"

if [[ ! -f .env ]]; then
    printf 'Создаю локальный .env со случайными паролями инфраструктуры…\n'
    umask 077
    random_password() {
        od -An -N24 -tx1 /dev/urandom | tr -d ' \n'
    }
    {
        printf '%s\n' '# Локальная конфигурация демо; файл игнорируется git.'
        printf 'POSTGRES_PASSWORD=%s\n' "$(random_password)"
        printf 'TC_MIGRATOR_PASSWORD=%s\n' "$(random_password)"
        printf 'TC_INGESTER_PASSWORD=%s\n' "$(random_password)"
        printf 'TC_QUERY_PASSWORD=%s\n' "$(random_password)"
        printf 'KEYCLOAK_ADMIN_PASSWORD=%s\n' "$(random_password)"
        printf '%s\n' 'DEMO_USER_PASSWORD=demo'
        printf '%s\n' 'NOACCESS_USER_PASSWORD=noaccess'
        printf '%s\n' 'POSTGRES_USER=tcs_admin'
        printf '%s\n' 'POSTGRES_DB=tracing'
        printf '%s\n' 'KEYCLOAK_ADMIN=admin'
        printf '%s\n' 'KAFKA_TOPIC_RETENTION_MS=21600000'
    } > .env
    chmod 600 .env
else
    printf 'Использую существующий .env без изменений.\n'
fi

printf '\nСобираю образы и запускаю весь стек. Нагрузка стартует автоматически.\n'
docker compose up --build -d

printf '\nОжидаю успешные одноразовые задания и healthy-статус всех сервисов…\n'
deadline=$((SECONDS + 900))
while ((SECONDS < deadline)); do
    ready=1

    for job in "${JOBS[@]}"; do
        container=$(docker compose ps -aq "$job" 2>/dev/null || true)
        if [[ -z "$container" ]]; then
            ready=0
            continue
        fi
        state=$(docker inspect --format '{{.State.Status}}' "$container")
        exit_code=$(docker inspect --format '{{.State.ExitCode}}' "$container")
        if [[ "$state" == exited && "$exit_code" != 0 ]]; then
            docker compose logs --no-color "$job" >&2 || true
            fail "Задание $job завершилось с кодом $exit_code"
        fi
        if [[ "$state" != exited || "$exit_code" != 0 ]]; then
            ready=0
        fi
    done

    for service in "${SERVICES[@]}"; do
        container=$(docker compose ps -q "$service" 2>/dev/null || true)
        if [[ -z "$container" ]]; then
            ready=0
            continue
        fi
        status=$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$container")
        if [[ "$status" == unhealthy || "$status" == dead ]]; then
            docker compose logs --tail=80 --no-color "$service" >&2 || true
            fail "Сервис $service имеет статус $status"
        fi
        if [[ "$status" != healthy ]]; then
            ready=0
        fi
        if [[ "$service" == load-generator ]]; then
            running=$(docker inspect --format '{{.State.Running}}' "$container")
            if [[ "$running" != true ]]; then
                docker compose logs --no-color load-generator >&2 || true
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
    load_logs=$(docker compose logs --no-color load-generator 2>/dev/null || true)
    if [[ "$load_logs" == *'"event": "operation_finished"'* ]]; then
        break
    fi
    sleep 2
done
if [[ "$load_logs" != *'"event": "operation_finished"'* ]]; then
    fail "Генератор не завершил ни одной бизнес-операции за 2 минуты"
fi

printf '\nДемо запущено и продолжает работу.\n\n'
printf 'UI:                 http://localhost:8080\n'
printf 'Пользователь:       demo\n'
printf 'Пароль:             demo (если .env создан этим скриптом; иначе пароль из вашего .env)\n'
printf 'Бизнес-API IdP:     http://localhost:8082\n'
printf 'Query API:          http://localhost:8081\n'
printf 'Keycloak:           http://localhost:9080\n\n'
printf 'Наблюдать нагрузку: docker compose logs -f --no-color load-generator\n'
printf 'Остановить нагрузку: docker compose stop load-generator\n'
printf 'Остановить стек:     docker compose down\n'
printf 'Удалить и данные:    docker compose down -v\n\n'
docker compose ps
