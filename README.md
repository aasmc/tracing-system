# Trace Collector System v2 — функциональное OpenSearch-демо

Этот репозиторий запускает полный путь трассировки в Docker: три инструментированных бизнес-сервиса экспортируют OTLP/protobuf в Kafka, TCS сохраняет документы **только в OpenSearch**, а React UI обращается к API, защищённому OIDC. Демо связывает три трейса одного входа, не сохраняя пароли, OTP, исходные коды авторизации или токены в трейсах и журналах.

Бизнес-модули описаны в [opentelemetry-demo/README.md](opentelemetry-demo/README.md), формат записей Kafka — в [starter README](tcs-v2/otlp-kafka-export-tracing-starter/README.md), эксплуатационные проверки — в [OpenSearch runbook](deploy/opensearch/runbook.md).

**Текущий статус:** Task 8.1 на commit `00f2a07` принят: TCS **513 тестов**, demo **12**, Python **25**, UI **74**. Это функциональная проверка одноузлового MVP, а не production benchmark. HA, sharding, production sizing/TLS/RBAC и snapshot restore отложены.

Реализация начинается с **пустого OpenSearch**. Переноса данных PostgreSQL, dual write, shadow consumer и reverse export нет. Старые PostgreSQL volumes/backups не читаются и не удаляются.

## Архитектура

```mermaid
flowchart LR
    browser[Браузер] -->|HTTP, loopback| ui[tc-ui]
    browser <-->|Authorization Code + S256| keycloak[Keycloak]
    ui -->|Bearer JWT| query[tc-query-api]
    query --> os[(OpenSearch<br/>1 node, 1 shard, 0 replicas)]

    load[Генератор] --> idp[idp-service]
    idp --> account[account-service]
    idp --> audit[audit-service]
    account --> audit

    idp -->|OTLP/protobuf| kafka[(Kafka<br/>otlp-traces)]
    account -->|OTLP/protobuf| kafka
    audit -->|OTLP/protobuf| kafka
    kafka --> ingester[tc-ingester]
    ingester -->|deterministic Bulk/create| os
    ingester -->|недекодируемые записи| dlq[(Kafka<br/>otlp-traces.dlq)]
    migrator[tc-opensearch-migrator] -->|templates, indices, aliases| os
```

Существует **ровно три бизнес-сервиса**:

| Трейс | Запрос верхнего уровня | Вызовы |
|---|---|---|
| T1 | IdP `POST /demo/login/first-factor` | IdP → проверка пароля в account → событие входа в audit |
| T2 | IdP `POST /demo/login/second-factor` | IdP → проверка OTP в account → событие входа в audit |
| T3 | IdP `POST /demo/login/token` | IdP → событие токена в audit |

T1/T2 связаны атрибутом `idp.auth_session_id`, T2/T3 — `oauth.authorization_code`, содержащим SHA-256-хеш кода, а не сам код. Поэтому операция `idp.login` объединяет все три трейса. Дополнительно индексируются `user_id`, `client_id`, `auth.factor` и `audit.event_type`. Целочисленный `otp.attempt` сохраняется в деталях спана, но не индексируется.

## Структура репозитория

```text
tracing-system/                  единственный git-репозиторий
├── docker-compose.yml
├── deploy/opensearch/          конфигурация и runbook
├── tcs-v2/                     Maven-реактор и starter TCS
└── opentelemetry-demo/         независимый Maven-проект в том же git
    ├── idp-service/
    ├── account-service/
    ├── audit-service/
    └── ui-e2e/
```

`opentelemetry-demo` не является submodule и не имеет отдельного HEAD. Проверка фактической структуры:

```bash
git rev-parse --show-toplevel
git -C opentelemetry-demo rev-parse --show-toplevel
git rev-parse HEAD
git -C opentelemetry-demo rev-parse HEAD
```

Обе команды `--show-toplevel` возвращают корень `tracing-system`; обе команды `rev-parse HEAD` возвращают один SHA. Базовая ревизия этой документации — `00f2a0750d2ef131491bf343a416a88efe3d4287`. Независимый sibling `otlp-kafka-export-tracing-starter/` v1 игнорируется git и не используется демо.

## Границы OpenSearch MVP

- Один узел `opensearchproject/opensearch:3.10.1`, `discovery.type=single-node`.
- Каждый индекс имеет один primary shard и ноль replicas; временные buckets не являются sharding-стратегией.
- `tc-opensearch-migrator` идемпотентно создаёт versioned templates, permanent indices, current/next ordinary buckets и read aliases. Несовместимые mapping/settings останавливают запуск.
- Обычные `span`, `attribute`, `resource` разбиваются по `receivedAt` на concrete UTC buckets по 10 минут. Permanent indices хранят important registry/copies, settings, operation, work/checkpoint и lease.
- Bulk использует deterministic `_id` и `create`; повтор 409 подтверждается realtime GET и `content_hash`. `refresh=true` на горячем пути не применяется: запись становится searchable по обычному refresh interval (в демо 100 мс).
- Чтения используют короткоживущий PIT и строго отклоняют timeout/partial shards. Публичные cursor не содержат PIT ID.
- Merge операций использует минимальный UUID, `mergedInto` tombstones и CAS/fencing. Обычный и important cleanup координируется lease-документами и fencing tokens.
- JDBC, Liquibase, DataSource, SQL partitions и PostgreSQL Testcontainers удалены. Проверки используют OpenSearch/Kafka Testcontainers.

HA, отказоустойчивость кластера, profile-M, production TLS/RBAC и snapshot restore **не реализованы и не проверены** в этом пакете.

## Требования и порты

Для обычного запуска достаточно Docker с Compose plugin; Java, Maven, Node.js и Python на хосте не требуются. Рекомендуется выделить не менее 4 CPU, 8 GiB RAM и 10 GiB диска для холодных сборок и стека.

| Адрес | Назначение |
|---|---|
| `http://localhost:8080` | TCS UI |
| `http://localhost:8081` | Query API health и защищённый `/api/**` |
| `http://localhost:8082` | Бизнес-API IdP |
| `http://localhost:9080` | Realm Keycloak |

Порты привязаны к `127.0.0.1`. OpenSearch, Kafka, account, audit, ingester и management-порт Keycloak на хост не публикуются. Диагностика OpenSearch выполняется внутри его контейнера, как показано в [runbook](deploy/opensearch/runbook.md).

## Холодный запуск

```bash
./start-demo.sh
```

Скрипт проверяет Docker, загружает `.env` и необязательный `.env.local`, собирает образы, запускает сервисы и ждёт healthy-статусов, успешных `kafka-init`/`migrator`/`keycloak-init` и первой бизнес-операции. Затем создаёт реальную downstream-ошибку, восстанавливает `audit-service`, запускает `demo-settings-init` и дожидается проекции, аналитики и важных данных. Стек и генератор остаются запущенными.

Пользователи UI:

- `demo`/`demo` — `tcs.read`;
- `admin`/`admin` — `tcs.read` и `tcs.admin`;
- `noaccess`/`noaccess` — нет scope TCS.

Локальные пароли переопределяются `DEMO_USER_PASSWORD`, `ADMIN_USER_PASSWORD` и `NOACCESS_USER_PASSWORD` в игнорируемом `.env.local`. Пароль администратора Keycloak задаётся отдельным `KEYCLOAK_ADMIN_PASSWORD`.

Управление:

```bash
docker compose logs -f --no-color load-generator
docker compose stop load-generator
docker compose down       # остановить, сохранить OpenSearch volume
docker compose down -v    # остановить и удалить данные этого project
```

Повторный запуск инициализатора не создаёт дубликаты: начальные виджеты и правила ищутся по имени.

### Ручной запуск и provisioning

```bash
docker compose up --build -d
docker compose ps -a
docker compose logs --no-color kafka-init migrator keycloak-init demo-settings-init
curl -fsS http://localhost:8081/actuator/health
curl -fsS http://localhost:8082/actuator/health
curl -fsS http://localhost:9080/realms/tcs/.well-known/openid-configuration
```

Ожидаемое состояние: `opensearch`, `kafka`, `ingester`, `query-api`, `keycloak`, три бизнес-сервиса, `tc-ui` и `load-generator` healthy; `kafka-init`, `migrator`, `keycloak-init` и `demo-settings-init` завершились с кодом 0. Оба топика имеют три партиции и replication factor 1.

Порядок запуска: healthy OpenSearch → успешный migrator; healthy Kafka → `kafka-init`; healthy Keycloak → `keycloak-init`; ingester/query-api ждут соответствующие задания; UI ждёт query-api и Keycloak; нагрузка запускается после IdP и Keycloak. При ручном запуске дождитесь `demo-settings-init` и появления данных отдельно.

<a id="guided-ui-journey"></a>
## Экскурсия по UI

1. Откройте **http://localhost:8080** и войдите как `demo`/`demo`.
2. На **Аналитике** (`/`) доступны пять начальных виджетов: все трейсы, трейсы `client_id=bookstore-web`, все операции, операции `idp.login` с тем же фильтром и группировка по `client_id`. Пресеты — 1, 5, 15, 30 минут и 1 час.
3. На **Важном** (`/important`) доступны статистика, фильтры и операции с важными members. Начальные правила на 24 часа сохраняют `user_id=user-000` и `exception=BadGateway`.
4. Найдите завершённую сессию в журнале генератора:

   ```bash
   docker compose logs --no-color load-generator
   ```

   Выбирайте запись, содержащую одновременно `"scenario":"success"` и `"outcome":"completed"`.
5. На **Поиске** (`/search`) используйте `idp.auth_session_id=<sessionId>`. Поиск возвращает T1/T2; операция `idp.login` по тому же значению показывает T1, T2, T3.
6. В T2 откройте детали спана: `otp.attempt` виден, но поиск `attr.otp.attempt=1` пуст. Глубокая ссылка имеет вид `/traces/<trace-id>?span=<span-id>`.
7. Войдите как `admin`/`admin` и откройте `/settings`. Новые виджеты и правила применяются без пересборки. Правило дополнительно обрабатывает живые ordinary трейсы через backfill. Optimistic `version` передаётся формой; при 409 перезагрузите актуальные настройки.

`demo` получает 403 на mutation API, `noaccess` — 403 на чтение TCS API, отсутствующий/недействительный JWT — 401. Скрытие кнопок не заменяет серверную авторизацию.

## NRT, аналитика и операции

OpenSearch — near-real-time хранилище: подтверждённый Bulk не означает мгновенную видимость в search. Дождитесь обычного refresh, не добавляйте `refresh=true` в ingest. Один бизнес-запрос получает согласованный PIT snapshot, но межстраничный keyset cursor остаётся «живым» и не содержит PIT ID.

Критерии виджета объединяются через AND. Трейс учитывается один раз независимо от числа подходящих спанов; ошибка означает хотя бы один ERROR-спан. Группировка возвращает не более 20 значений по убыванию count и затем по значению; `groupsTruncated=true` обозначает обрезание. Счётчики точные, приближённая `cardinality` не используется.

Операции читаются из фоновой проекции, поэтому она eventually consistent. `dataAsOf` на странице операции показывает checkpoint, а в аналитике — момент серверного снимка. Поздние связи могут слить два экземпляра: winner имеет минимальный UUID, loser остаётся временным `mergedInto` tombstone; читатель разрешает цепочку и не дублирует результат.

Обычная аналитика: default/max `1h`, пресеты `1m,5m,15m,30m,1h`. Важная статистика: default `24h`, пресеты `5m,15m,1h,6h,24h`, max `168h`. Нулевой/некорректный window даёт 400, превышение max — `ANALYTICS_WINDOW_TOO_LARGE`.

## Retention

Обычное окно по умолчанию — один час, bucket — 10 минут, заранее создаётся 30 минут покрытия. Фактическое время хранения ограничено сеткой и `drop-grace`, а не обещанием «ровно 60 минут». Maintenance удаляет expired buckets сначала из read aliases, затем из OpenSearch, проверяя lease перед destructive шагами. Late write не воскрешает удалённый bucket.

Правила важности объединяют критерии через AND, разные включённые правила — через OR. Совпадение делает важным весь трейс, включая поздние спаны. `expiresAt` вычисляется от первого `receivedAt`; replay не продлевает срок. Отключение/удаление правила и уменьшение retention не меняют уже выданный `expiresAt`.

После ordinary expiry важный трейс доступен по прежнему URL и важному поиску. После собственного `expiresAt` registry переводится в невидимый `DELETING`; attributes, spans, resources и затем registry удаляются с per-trace fencing token. Операция может иметь `partial=true`, если часть ordinary members уже отсутствует.

<a id="business-load-generator"></a>
## Генератор бизнес-нагрузки

| Переменная | Compose/default | Контракт |
|---|---|---|
| `LOAD_RATE` | `1` / `1.0` | Полных входов в секунду, `0 < rate <= 10000` |
| `LOAD_WORKERS` | `2` | Рабочие потоки, `1…128` |
| `LOAD_USERS` | `50` | Каталог `user-000`…`user-049` |
| `LOAD_DURATION` | не задано | Необязательная длительность в секундах |
| `LOAD_SEED` | `42` / `0` | Детерминированный seed |
| `LOAD_BASE_URL` | `http://idp-service:8082` | Абсолютный base URL |
| `LOAD_REQUEST_TIMEOUT` | `1.0` | `0 < timeout <= 120` секунд |

Распределение: 80% успешных входов, 10% с исправленным OTP, 5% с неверным паролем и новым входом, 5% с отклонённым повтором кода. Это функциональная нагрузка, не profile-M benchmark.

```bash
docker compose pause load-generator
docker compose unpause load-generator
docker compose stop load-generator
docker compose start load-generator

# Конечный пятиминутный прогон после stop фонового генератора:
docker compose --profile verify run --rm --no-deps \
  -e LOAD_DURATION=300 -e LOAD_RATE=1 -e LOAD_WORKERS=2 -e LOAD_SEED=42 \
  load-generator
```

Код 0 означает отсутствие failed/interrupted операций; конфигурационная ошибка возвращает 2. Безопасные JSON-логи содержат счётчики и session ID, но не секреты.

## Query API и OpenAPI

Публичный OIDC client — `tcs-ui`; токены получаются через Authorization Code + S256 в realm `tcs`. Синтетический бизнес-токен `at-…` не является Keycloak JWT. Канонический API и ProblemDetail находятся в [tc-query-api.openapi.yaml](tcs-v2/tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml).

| Назначение | Endpoints `/api/v2` |
|---|---|
| Поиск | `GET /traces`, `/traces/{traceId}`, `/spans/{spanId}`, `/attribute-keys` |
| Операции | `GET /business-operation-definitions`, `/business-operations/{definition}`, `/traces/{traceId}/business-operations` |
| Аналитика | `GET /analytics`, `/analytics/options`, `/analytics/attribute-values` |
| Виджеты | `GET/POST /analytics/widgets`, `PUT/DELETE /analytics/widgets/{id}` |
| Важное | `GET/POST /important-rules`, `PUT/DELETE /important-rules/{id}`, `/important-traces`, `/important-traces/stats`, `/important-operations` |

Все перечисленные GET требуют `tcs.read`; mutations требуют `tcs.admin`. Типичные ошибки: 400 — неверный критерий/window; 401 — нет/неверен JWT; 403 — недостаточен scope; 404 — отсутствует ресурс; 409 — stale settings version; 503 — OpenSearch query timeout, сузьте период или уберите группировку.

## Разработка и проверка

Для разработки нужны Java 25, Maven, Node.js/npm, Python 3 и Docker.

```bash
# Полный TCS: unit/integration, OpenSearch/Kafka Testcontainers, Spotless, JaCoCo
cd tcs-v2
mvn verify

# Установить dependencies для независимого demo (не заменяет verify)
mvn install -pl otlp-kafka-export-tracing-starter,tc-ingester,tc-query-api,tc-test-infra -am \
  -DskipTests -Djacoco.skip=true

cd ../opentelemetry-demo
./mvnw verify

# Python contracts, без live services
cd ..
python3 -B -m unittest discover -s deploy/demo/load-generator -v
python3 -B -m unittest discover -s deploy/demo/verify -v
python3 -B -m unittest discover -s deploy/demo/settings-init -v

# UI
cd tcs-v2/tc-ui
npm ci
npm run generate-api
npm run typecheck
npm test
npm run build
```

Принятые текущие результаты: **TCS 513**, **demo 12**, **Python 25**, **UI 74**. Детали и ограничения зафиксированы в [Task 8.1 acceptance](agent/orchestration/reports/os-phase8-code-acceptance.md). Используйте `mvn spotless:apply` и `./mvnw spotless:apply` перед соответствующими verify.

### Изолированные live-проверки

```bash
deploy/demo/verify/run-live.sh /tmp/tcs-os-live
deploy/demo/analytics/run-analytics.sh /tmp/tcs-os-analytics
deploy/demo/retention/run-retention.sh /tmp/tcs-os-ordinary-retention
deploy/demo/retention/run-important-retention.sh /tmp/tcs-os-important-retention
deploy/opensearch/verify/check-acceptance.sh /tmp/tcs-os-acceptance
```

Runner'ы используют собственные Compose project names и удаляют только свои ресурсы. Они не очищают интерактивный default-стек. `check-acceptance.sh` дополнительно запускает полный TCS/UI verify и оставляет успешный интерактивный стек запущенным; не запускайте его против занятых портов без отдельного project lifecycle.

Прежние PostgreSQL-доказательства сохранены в `agent/orchestration/reports/7-live-complete.md`, `A9-demo.md`, `A9-infra-review.md` и `A9-browser-review.md` **как история**. Их SQL-команды и счётчики не описывают текущий OpenSearch runtime.

## Диагностика

```bash
docker compose ps -a
docker compose logs --no-color --tail=200 ingester query-api idp-service account-service audit-service
docker compose logs --no-color kafka-init migrator keycloak-init demo-settings-init
curl -fsS http://localhost:8081/actuator/health
curl -fsS http://localhost:8082/actuator/health

docker compose exec -T ingester wget -qO- http://127.0.0.1:8080/actuator/health
docker compose exec -T ingester wget -qO- http://127.0.0.1:8080/actuator/prometheus
```

Проверка индексов, aliases, Bulk/ingest metrics, consumer lag, retention и cleanup находится в [deploy/opensearch/runbook.md](deploy/opensearch/runbook.md). Snapshot/TLS/RBAC production темы там явно отмечены как отложенные, а не как проверенные возможности.
