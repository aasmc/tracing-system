# Демо входа OpenTelemetry с тремя сервисами

Этот независимый Maven-проект содержит **ровно три исполняемых бизнес-сервиса**. Он демонстрирует распространение W3C, декларативные типизированные атрибуты спанов, экспорт OTLP/protobuf в Kafka и корреляцию входа между трейсами через настоящий starter TCS v2.

Для полного стека Docker, сценария Keycloak/UI, управления генератором, защищённого query API, диагностики, live-доказательств и очистки используйте [корневой README всего стека](../README.md). Этот файл посвящён бизнес-модулям и процессу их разработки.

## Модули и граф вызовов

| Модуль | Порт по умолчанию | Назначение |
|---|---:|---|
| `idp-service` | 8082 | Публичный трёхэтапный вход, ограниченное состояние сессий/хешей кодов, нижестоящие вызовы account/audit, `GET /hello` |
| `account-service` | 8083 | Проверка синтетических паролей/OTP, вызовы audit |
| `audit-service` | 8084 | Ограниченный журнал событий безопасности входа/токена в памяти |

Все три являются приложениями Spring Boot 4.1.3/Java 25 и напрямую зависят от `ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0-SNAPSHOT`. Каждый объявляет явный `W3CTraceContextPropagator`, поэтому инструментированные вызовы `RestClient` распространяют текущий серверный трейс даже при отключённом тестовом экспорте.

```mermaid
flowchart LR
    client[Клиент или генератор нагрузки]
    idp[idp-service]
    account[account-service]
    audit[audit-service]
    kafka[(otlp-traces)]

    client -->|T1 first-factor| idp
    client -->|T2 second-factor| idp
    client -->|T3 token| idp
    idp -->|T1/T2 проверка пароля или OTP| account
    idp -->|T1/T2 событие входа; T3 событие токена| audit
    account -->|событие входа| audit
    idp --> kafka
    account --> kafka
    audit --> kafka
```

- **T1:** `POST /demo/login/first-factor` → IdP → проверка пароля account → событие входа audit.
- **T2:** `POST /demo/login/second-factor` → IdP → проверка OTP account → событие входа audit.
- **T3:** `POST /demo/login/token` → IdP → событие токена audit.

Три вызова верхнего уровня намеренно создают три отдельных трейса. Определение `idp.login` восстанавливает одну операцию по `idp.auth_session_id` в T1/T2 и SHA-256 `oauth.authorization_code` в T2/T3.

## Атрибуты трейсов и политика секретов

| Атрибут | Тип | Индексируется? | Значение |
|---|---|---|---|
| `idp.auth_session_id` | string | да | Выданная сервером сессия; связывает T1/T2 |
| `oauth.authorization_code` | string | да | SHA-256-хеш одноразового кода; связывает T2/T3 |
| `user_id` | string | да | Синтетическая учётная запись пользователя |
| `client_id` | string | да | Бизнес-клиент, обычно `bookstore-web` |
| `auth.factor` | string | да | `PASSWORD` или `SMS` |
| `audit.event_type` | string | да | Событие audit, например `PASSWORD_VERIFIED` или `TOKEN_ISSUED` |
| `otp.attempt` | integer | **нет** | Сохранённая попытка второго фактора; видна в деталях спана, но отсутствует среди ключей поиска |

Starter применяет `@TraceAttribute`/`@TraceAttributes` после нормального возврата метода и сохраняет числовые типы. Экспортёр отправляет одну запись Kafka на трейс за batch, с ключом trace ID, байтами OTLP/protobuf `ExportTraceServiceRequest` и повторяющимися заголовками `tcs-searchable-attribute`. См. [контракт записей starter](../tcs-v2/otlp-kafka-export-tracing-starter/README.md).

Никогда не записывайте в трейсы или журналы исходные пароли, OTP, коды авторизации, бизнес-токены доступа, пароли Keycloak или пароли базы данных. Состояние account хранит хеши учётных данных. IdP вычисляет SHA-256-хеш кода до аннотирования, сохранения состояния или использования в audit. Исходный код и синтетический токен существуют только в бизнес-ответе и локальных переменных потока.

## HTTP API

### Публичные endpoints IdP

| Endpoint | Запрос | Успешный ответ |
|---|---|---|
| `POST /demo/login/first-factor` | `clientId`, `username`, `password` | `SESSION_ISSUED`, `userId`, `factor`, `sessionId` |
| `POST /demo/login/second-factor` | `sessionId`, `otp`, положительное целое `attempt` | `CODE_ISSUED`, `userId`, `clientId`, `factor`, `authorizationCode` |
| `POST /demo/login/token` | `clientId`, `code` | `TOKEN_ISSUED`, `userId`, синтетический `accessToken` |
| `GET /hello` | — | `{"message":"Hello, OpenTelemetry!"}` |

Бизнес-отклонения обрабатываются намеренно: неверный пароль или OTP возвращает 401; неизвестная либо вытесненная сессия и недействительный или уже использованный код авторизации возвращают 400. Успешный второй фактор атомарно завершает сессию, поэтому конкурентные попытки выдают ровно один код. Код привязан к выдавшему его `clientId`: другой клиент получает тот же общий ответ HTTP 400, а код остаётся действительным и успешное событие audit не создаётся; выдавший клиент всё ещё может использовать код. При успешном обмене токена код аннулируется, поэтому его повторное использование отклоняется. Тайм-аут нижестоящего вызова отображается в 504, а другая ошибка нижестоящего вызова — в 502 с `DOWNSTREAM_CALL_FAILED`.

Endpoints account и audit являются внутренними API между сервисами:

- account: `POST /internal/accounts/password-verifications` и `/otp-verifications`;
- audit: `POST /internal/audit/login-events` и `/token-events` (202 Accepted).

Корневой Compose не публикует порты account или audit на хост.

### Синтетические учётные записи

Детерминированная учётная запись для ручного сценария:

```text
username: u-42
password: secret
OTP:      123456
clientId: bookstore-web
```

Каталог нагрузки также содержит `user-000`…`user-049`; пользователь `NNN` имеет пароль `demo-password-NNN` и шестизначный OTP `NNNNNN` с ведущими нулями. Это общедоступные синтетические тестовые данные, а не учётные данные развёртывания.

Пользователи Keycloak `demo` и `noaccess` являются отдельными учётными записями UI, чьи пароли берутся из корневого `.env` и необязательного `.env.local`. Бизнес-токен доступа `at-…` **не** является Keycloak OIDC JWT и не может авторизовать TCS query API.

## Запуск через полный стек

Из корня родительского репозитория используйте готовый демонстрационный `.env` и выполните:

```bash
docker compose up --build -d
docker compose ps -a
```

Docker выполняет оба необходимых шага Maven внутри сборки бизнес-образа: устанавливает starter и необходимые E2E-артефакты TCS **с parent POM** через `-am`, затем упаковывает выбранный модуль демо. Maven-репозиторий хоста или существующий каталог `target` не используются.

IdP доступен по адресу `http://localhost:8082`. Корневой стек также запускает непрерывную нагрузку; остановите её перед ручным детерминированным потоком, если важны изолированные доказательства:

```bash
docker compose stop load-generator
```

### Ручной поток из трёх запросов

Verifier выполнил этот же поток против реальных сервисов во всех трёх холодных запусках 7-live. Приведённые ниже shell-команды предназначены для ручного повторения и не учитывались как отдельная независимая проверка реального стека. Для них требуются curl и Python 3, который используется только для разбора JSON; не выводите код авторизации или токен.

```bash
FIRST=$(curl -fsS http://localhost:8082/demo/login/first-factor \
  -H 'Content-Type: application/json' \
  -d '{"clientId":"bookstore-web","username":"u-42","password":"secret"}')
SESSION_ID=$(python3 -c 'import json,sys; print(json.load(sys.stdin)["sessionId"])' <<<"$FIRST")
printf 'sessionId=%s\n' "$SESSION_ID"

SECOND=$(curl -fsS http://localhost:8082/demo/login/second-factor \
  -H 'Content-Type: application/json' \
  -d "{\"sessionId\":\"$SESSION_ID\",\"otp\":\"123456\",\"attempt\":1}")
CODE=$(python3 -c 'import json,sys; print(json.load(sys.stdin)["authorizationCode"])' <<<"$SECOND")

TOKEN_RESPONSE=$(curl -fsS http://localhost:8082/demo/login/token \
  -H 'Content-Type: application/json' \
  -d "{\"clientId\":\"bookstore-web\",\"code\":\"$CODE\"}")
python3 -c 'import json,sys; value=json.load(sys.stdin); value.pop("accessToken", None); print(json.dumps(value, indent=2))' <<<"$TOKEN_RESPONSE"

# Ожидаемое бизнес-отклонение повторного использования одноразового кода: HTTP 400.
curl -sS -o /dev/null -w 'replay: %{http_code}\n' http://localhost:8082/demo/login/token \
  -H 'Content-Type: application/json' \
  -d "{\"clientId\":\"bookstore-web\",\"code\":\"$CODE\"}"

# После завершения удалите исходные значения из этой shell.
unset FIRST SECOND CODE TOKEN_RESPONSE
```

Скопируйте `SESSION_ID` в критерий `idp.auth_session_id` UI и форму операции `idp.login`. После приёма записей операция имеет три полосы, а прямой поиск сессии возвращает T1/T2. [Экскурсия по корневому UI](../README.md#guided-ui-journey) описывает панель `otp.attempt` T2 с глубокой ссылкой и проверку неиндексированного поиска.

## Как демо наполняет аналитику и важные трейсы

Бизнес-сервисы только экспортируют обычные спаны с типизированными индексируемыми атрибутами. В них **нет** специальной классификации «виджет», «важный пользователь» или «важная ошибка»: правила работают с теми же OTLP-данными, которые поступили бы от любого другого инструментированного приложения.

Генератор выбирает синтетических `user-000`…`user-049` и выполняет успешные/ошибочные бизнес-сценарии с `client_id=bookstore-web`; изолированный analytics runner дополнительно создаёт потоки с другими `client_id` для проверки группировки и generic-виджетов. `start-demo.sh` временно останавливает `audit-service`, чтобы получить настоящий downstream 502, после чего восстанавливает сервис. Одноразовый `demo-settings-init` через admin API создаёт пять generic-виджетов и два правила на 24 часа:

- `user_id=user-000` сохраняет успешные и другие трейсы конкретного синтетического пользователя;
- `exception=BadGateway` сохраняет трейсы реальной downstream-ошибки.

Поэтому на `/` видны общие и отфильтрованные счётчики трейсов/операций и группировка по `client_id`, а на `/important` — как успешные, так и ошибочные важные трейсы. Администратор может добавить собственные критерии на `/settings` без изменения и пересборки бизнес-сервисов. Проекция бизнес-операций обновляется в фоне; её актуальность видна по `dataAsOf`.

## Состояние, конфигурация и поведение при перезапуске

- IdP хранит не более 1,000 сессий и 1,000 хешей кодов авторизации, вытесняя самые старые записи. Успешный второй фактор удаляет сессию; погашение кода синхронизировано и допускается только один раз.
- Audit хранит не более 1,000 неизменяемых снимков событий, вытесняя самые старые. Перезапуск IdP или audit теряет состояние в памяти.
- Добавление событий audit и чтение снимков синхронизированы; вызывающие стороны получают неизменяемые записи событий и копии снимков.
- Значения нижестоящих сервисов IdP по умолчанию: account `http://localhost:8083` и audit `http://localhost:8084`; значение audit для account по умолчанию — `http://localhost:8084`. Корневой Compose заменяет их именами сервисов.
- Тайм-ауты connect/read по умолчанию равны 1 с/3 с и могут задаваться `ACCOUNT_CONNECT_TIMEOUT`, `ACCOUNT_READ_TIMEOUT`, `AUDIT_CONNECT_TIMEOUT` и `AUDIT_READ_TIMEOUT` (те же имена audit применяются в окружении account).
- Все модули по умолчанию используют `OTEL_KAFKA_TOPIC=otlp-traces` и `KAFKA_BOOTSTRAP_SERVERS=localhost:9092`. Корневой Compose предоставляет `kafka:9092` внутри сети.
- Actuator health доступен на собственном порту каждого модуля. Health account/audit является внутренним в корневом Compose.

Устаревший файл Compose только для Kafka во вложенном проекте удалён. Используйте корневой стек Compose для полного окружения и его внутренний listener `kafka:9092`; не запускайте рядом второй брокер host-9092.

## Разработка и проверка

Используйте Java 25 и Docker. Перед сборкой этого независимого проекта установите в локальный Maven-репозиторий starter, ingester, Query API, test-infra и их parent: последние три артефакта нужны сквозному `IdpLoginE2EIT`, который запускает пять настоящих приложений с Testcontainers Kafka/PostgreSQL.

```bash
cd ../tcs-v2
mvn install -pl otlp-kafka-export-tracing-starter,tc-ingester,tc-query-api,tc-test-infra -am -DskipTests -Djacoco.skip=true
mvn verify
cd ../opentelemetry-demo
./mvnw verify
```

Установка с `-DskipTests` подготавливает только зависимости; последующие два `verify` являются обязательными проверками исходного кода.

Финальный результат реактора после добавления сквозного `IdpLoginE2EIT` — **28/28 тестов пройдено**:

- 3 существующих Surefire-теста;
- 12 интеграционных тестов IdP, включая полный путь трёх запросов через реальные Kafka/PostgreSQL, starter, ingester и защищённый Query API;
- 8 интеграционных тестов account;
- 5 интеграционных тестов audit.

Интеграционные тесты охватывают полное/неуспешное поведение входа, корреляцию только по хешу, типизированные/индексируемые атрибуты, сканирование секретов, ограниченное состояние, обнаружение реального экспортёра/имён сервисов с Kafka `MockProducer`, а также реальные вызовы `RestClient` к WireMock, включая `traceparent`, тайм-ауты и поведение ошибок. `IdpLoginE2EIT` отдельно доказывает получение трёх распределённых трейсов одной операции через настоящий TCS. `verify` также запускает Spotless и JaCoCo и упаковывает все три исполняемых JAR. Общая тестовая модель находится в test JAR account-service; IdP получает основные классы account/audit через артефакты с classifier `original`, присоединяемые на фазе `package` после Spring Boot repackage. Четвёртого бизнес-модуля не существует.

Полезные сфокусированные команды:

```bash
./mvnw spotless:apply
./mvnw test
./mvnw verify -pl idp-service -am
```

`./mvnw test` запускает только Surefire-тесты; используйте `./mvnw verify` для полной проверки из 28 тестов. Корневому `mvn verify` требуется Docker для TCS Testcontainers. Сборки образов Docker используют `-DskipTests`; они не заменяют проверку исходного кода.

## Нагрузка и проверка реальным браузером

Реализация генератора находится в родительском репозитории по пути `deploy/demo/load-generator/load_generator.py`, а не в четвёртом Maven-модуле. Он выполняет полные бизнес-потоки с ограниченной очередью/workers, детерминированной смесью сценариев, ограниченными повторами, безопасными JSON-журналами, конечной длительностью и graceful drain по SIGINT/SIGTERM. Значения по умолчанию, управление и проверенная пятиминутная команда находятся в [корневом руководстве по нагрузке](../README.md#business-load-generator).

Реальные сценарии Keycloak/Chromium находятся в `ui-e2e`: базовый journey, аналитика/настройки/важный экран и shortened retention. Используйте скрипт-обёртки родительского репозитория — они создают необходимые бизнес-данные и передают идентификаторы в Playwright:

```bash
cd ..
deploy/demo/verify/run-live.sh /tmp/tcs-demo-live-run
deploy/demo/analytics/run-analytics.sh /tmp/tcs-demo-analytics
deploy/demo/retention/run-important-retention.sh /tmp/tcs-demo-important-retention
```

Первый runner проверяет исходный поиск/операции, query API, продолжение работы после DLQ, сбой и восстановление PostgreSQL, нагрузку ограниченной длительности и отсутствие секретов. Второй добавляет реальные admin/reader-проверки, переключение окон, создание виджета без пересборки, важные успешные/ошибочные трейсы, waterfall и трёхтрейсовую операцию. Третий доказывает доступность важного трейса после обычного expiry, `partial=true` у операции, затем исчезновение трейса и cleanup после собственного expiry.

Простой `npm test` в `ui-e2e` без окружения и данных runner'а не является поддерживаемой проверкой реального стека. Все сценарии используют настоящую форму Keycloak и не подменяют API через MSW или route interception.

Все три runner'а удаляют через traps только свои изолированные контейнеры, тома и сети Compose, оставляя каталоги доказательств. Они не выполняют очистку default-стека. Интерактивный `./start-demo.sh`, наоборот, оставляет стек и нагрузку запущенными; для него `docker compose down` сохраняет PostgreSQL volume, а `docker compose down -v` намеренно удаляет данные.

Три финальных холодных запуска базового демо в `../agent/orchestration/reports/7-live-complete.md` прошли L-08…L-12. Каждый пятиминутный нагрузочный тест завершил **300/300 операций без ошибок**, финальное отставание Kafka составило 0, перезапусков сервисов и OOM не было. Принятые A9-прогоны аналитики и retention, их доказательства и независимые **APPROVE** описаны в `../agent/orchestration/reports/A9-demo.md`, `A9-infra-review.md` и `A9-browser-review.md`. Это функциональные дымовые проверки, а не производственный бенчмарк.

## Безопасность и очистка

Этот проект использует синтетические учётные записи и состояние демо в памяти. Он не предоставляет производственное хранение учётных данных, безопасность токенов, TLS, долговечный журнал audit или высокую доступность. Следуйте корневому руководству для loopback-портов, ролей `tcs.read`/`tcs.admin`, одночасового хранения обычных трейсов, отдельного retention важных трейсов, шестичасового хранения Kafka по умолчанию и различия между `down` и `down -v`.

Очистите созданные артефакты демо из этого каталога командой:

```bash
./mvnw clean
rm -rf ui-e2e/node_modules ui-e2e/test-results
```

Скрипт-обёртка реальных запусков удаляет свои изолированные контейнеры, тома и сети Compose, но намеренно оставляет каталог доказательств и локальные образы Docker. Корневой `.env` содержит только общедоступные демонстрационные пароли и хранится в Git; личные переопределения следует размещать в игнорируемом `.env.local`.
