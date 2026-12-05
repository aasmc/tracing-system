# Trace Collector System v2 — полнофункциональное демо

Этот репозиторий запускает полный путь трассировки в Docker: три инструментированных бизнес-сервиса экспортируют записи OTLP/protobuf в Kafka, TCS сохраняет их в PostgreSQL, а React UI запрашивает их через API, защищённый OIDC. Демо создаёт три трейса для одного входа и связывает их, не сохраняя учётные данные, OTP, исходные коды авторизации или токены в трейсах и журналах.

Этот файл является точкой входа для всего стека. Бизнес-модули и их API описаны в [opentelemetry-demo/README.md](opentelemetry-demo/README.md); формат записей Kafka определён в [tcs-v2/otlp-kafka-export-tracing-starter/README.md](tcs-v2/otlp-kafka-export-tracing-starter/README.md).

**Статус проверки: функциональное демо и Phase 7-0…7-3 приняты.** Java E2E получил независимый **APPROVE**, Collector compatibility и retention — **ACCEPT**. Полный backend проходит 366 тестов, демо — 28/28. Актуальный frozen-tree запуск `/tmp/tcs-live-functional-final-clean/` прошёл L-08…L-12 с настоящими Keycloak и Chromium, DLQ, приостановкой/восстановлением PostgreSQL, 300/300 бизнес-операций и одинаковыми source-tree хешами в начале и конце. Три предыдущих холодных запуска Phase 7-0 также приняты. Нагрузочный сценарий проверяет работоспособность системы, а не измеряет предельную производственную ёмкость. Failover, profile-M benchmarks и production setup по указанию пользователя не входят в текущий объём.

## Архитектура

```mermaid
flowchart LR
    browser[Браузер] -->|HTTP, loopback| ui[tc-ui]
    browser <-->|Authorization Code + S256| keycloak[Keycloak]
    ui -->|Bearer JWT| query[tc-query-api]
    query --> postgres[(PostgreSQL)]

    load[Генератор бизнес-нагрузки] --> idp[idp-service]
    idp --> account[account-service]
    idp --> audit[audit-service]
    account --> audit

    idp -->|OTLP/protobuf| kafka[(Kafka<br/>otlp-traces)]
    account -->|OTLP/protobuf| kafka
    audit -->|OTLP/protobuf| kafka
    kafka --> ingester[tc-ingester]
    ingester --> postgres
    ingester -->|недекодируемые записи| dlq[(Kafka<br/>otlp-traces.dlq)]
    migrator[tc-schema-migrator] --> postgres
```

Существует **ровно три бизнес-сервиса**. Их граф вызовов и границы трейсов:

| Трейс | Запрос верхнего уровня | Вызовы в трейсе |
|---|---|---|
| T1 | IdP `POST /demo/login/first-factor` | IdP → проверка пароля в account → событие входа в audit |
| T2 | IdP `POST /demo/login/second-factor` | IdP → проверка OTP в account → событие входа в audit |
| T3 | IdP `POST /demo/login/token` | IdP → событие токена в audit |

Каждый нижестоящий вызов `RestClient` распространяет W3C `traceparent`. T1 и T2 используют общий индексируемый атрибут `idp.auth_session_id`. T2 и T3 используют общий атрибут `oauth.authorization_code`, значением которого является **шестнадцатеричный SHA-256-хеш из 64 символов в нижнем регистре**, а не сам одноразовый код. Поэтому операция `idp.login` начинается с идентификатора сессии и по хешу кода связывает все три трейса.

Дополнительные индексируемые аннотации: `user_id`, `client_id`, `auth.factor` и `audit.event_type`. `otp.attempt` намеренно **сохраняется как целочисленный атрибут спана, но не индексируется**: он присутствует в деталях спана, отсутствует в списке индексируемых ключей и не даёт результатов поиска по атрибутам. Пароли, OTP, исходные коды авторизации, бизнес-токены доступа, пароли Keycloak и пароли базы данных никогда не должны становиться значениями аннотаций или сообщениями журналов.

## Структура репозитория и совместимые ревизии

Ожидаемая структура:

```text
tracing-system/                  корневой git-репозиторий
├── docker-compose.yml
├── tcs-v2/                      Maven-реактор и starter TCS
└── opentelemetry-demo/          независимый вложенный git-репозиторий
    ├── idp-service/
    ├── account-service/
    ├── audit-service/
    └── ui-e2e/                  реальный сценарий Keycloak/Chromium
```

`opentelemetry-demo` игнорируется корневым репозиторием; это **не** submodule и не модуль корневого реактора. Корневой Compose собирает оба рабочих дерева вместе. Демо должно оставаться на ревизии, соответствующей корневой документации и коду; нельзя считать совместимыми два произвольных `HEAD`.

Текущая ревизия вложенного демо — **`a556f9bb2e2809a2c950c2cd1a55cacfec8a7867`**. Она включает принятое демо Phase 7-0 и сквозной `IdpLoginE2EIT` Phase 7-1: 28/28 тестов, чистый Maven `package` и реальная no-cache Docker-сборка успешны. Предыдущая ревизия **`62332b809729d8731dd8bdc41658a2df7309fe07`** сохранена в доказательствах трёх принятых live-запусков Phase 7-0.

Используйте текущую ревизию и следующий процесс для корневого коммита и отчёта о выполнении:

```bash
# Воспроизведите проверенную вложенную ревизию точно.
DEMO_SHA=a556f9bb2e2809a2c950c2cd1a55cacfec8a7867
test "$(git -C opentelemetry-demo rev-parse HEAD)" = "$DEMO_SHA"
# Если требуется checkout: git -C opentelemetry-demo checkout "$DEMO_SHA"

# Зафиксируйте корневой репозиторий отдельно. Только после этого получите его SHA:
ROOT_SHA=$(git rev-parse HEAD)
# Запишите ROOT_SHA, DEMO_SHA, финальные пути, хеши и объединения отпечатков в корневой отчёт.
# Корневой коммит не может содержать собственный SHA.
```

После любого обновления вложенного репозитория повторите сборку демо и полную live-проверку, прежде чем записывать новую пару. Финальные хеши доказательств и полные сведения о происхождении исходного кода ниже связывают принятые результаты с фактически выполненным содержимым.

## Требования и порты

Для обычного запуска **достаточно Docker с Compose plugin**; Java, Maven, Node.js и Python на хосте не требуются. При сборке образов Docker устанавливает starter, необходимые сквозному тесту артефакты TCS и их parent внутри сборки образа. Выделите как минимум рекомендуемые **4 CPU, 8 GiB RAM и 10 GiB свободного диска** для холодных сборок и стека.

Зарезервируйте следующие loopback-порты:

| Адрес на хосте | Назначение |
|---|---|
| `http://localhost:8080` | TCS UI |
| `http://localhost:8081` | Query API; `/api/**` требует Keycloak JWT |
| `http://localhost:8082` | Бизнес-API IdP |
| `http://localhost:9080` | Realm Keycloak и вход через браузер |

Все четыре порта привязаны к `127.0.0.1`. PostgreSQL, Kafka, account, audit, ingester и management-порт Keycloak не публикуются на хост. Устаревший файл Compose только для Kafka во вложенном демо удалён; используйте только корневой стек и не запускайте рядом с ним второй брокер host-9092.

## Холодный запуск

### Одним скриптом с непрерывной нагрузкой

```bash
./start-demo.sh
```

Скрипт проверяет Docker, использует готовый `.env` с общедоступными демонстрационными паролями, собирает образы, поднимает весь стек и ждёт healthy-статусов, успешных bootstrap-заданий и первой завершённой бизнес-операции. Стек и непрерывный генератор остаются запущенными. Откройте **http://localhost:8080** и войдите как `demo`/`demo`. Скрипт можно безопасно повторять: существующие данные не перезаписываются. Для личных настроек создайте игнорируемый Git файл `.env.local`; скрипт автоматически применит его поверх `.env`. Если переопределён `DEMO_USER_PASSWORD`, для входа используйте его вместо `demo`.

Управление после запуска:

```bash
docker compose logs -f --no-color load-generator  # операции в реальном времени
docker compose stop load-generator               # остановить только нагрузку
docker compose down                              # остановить стек, сохранить данные
docker compose down -v                           # остановить стек и удалить данные
```

### Настройка конфигурации

Репозиторий содержит готовый `.env` с заведомо общедоступными учётными данными, предназначенными **только для локального демо**. Дополнительная подготовка не нужна. `.env.example` повторяет эти значения как наглядный шаблон.

Не используйте демонстрационные пароли в других окружениях. Для локальных изменений создайте `.env.local` — этот файл игнорируется Git. `start-demo.sh` загружает `.env`, а затем `.env.local`, поэтому во втором файле достаточно указать только переопределяемые переменные. При прямом вызове Compose передайте оба файла:

```bash
docker compose --env-file .env --env-file .env.local up --build -d
```

По умолчанию используются база `tracing`, администратор PostgreSQL `tcs_admin`, администратор Keycloak `admin`, пользователи UI `demo`/`demo` и `noaccess`/`noaccess`, а также срок хранения топиков Kafka `21600000` мс (шесть часов).

### Ручной запуск

1. Из корня репозитория выполните холодную сборку и запустите всё:

   ```bash
   docker compose up --build
   ```

   Используйте `docker compose up --build -d` для фонового режима. В трёх финальных принятых запусках применялась эквивалентная явная последовательность `docker compose --profile verify build`, затем `docker compose up -d`, после холодного `down -v --remove-orphans`.

2. Проверьте работоспособность и три одноразовых задания:

   ```bash
   docker compose ps -a
   docker compose logs --no-color kafka-init migrator keycloak-init
   curl -fsS http://localhost:8081/actuator/health
   curl -fsS http://localhost:8082/actuator/health
   curl -fsS http://localhost:9080/realms/tcs/.well-known/openid-configuration
   ```

   Ожидаемое устойчивое состояние: `postgres`, `kafka`, `ingester`, `query-api`, `keycloak`, `idp-service`, `account-service`, `audit-service`, `tc-ui` и первоначальный непрерывный `load-generator` имеют статус healthy. `kafka-init`, `migrator` и `keycloak-init` показывают код выхода **0**. Оба топика Kafka имеют три партиции и replication factor 1.

Зависимости запуска обеспечивают следующий порядок:

- healthy PostgreSQL → успешный migrator;
- healthy Kafka → успешная инициализация топиков;
- healthy Keycloak → успешная инициализация пользователей и scope;
- account и audit запускаются после инициализации Kafka/Keycloak, затем IdP ожидает оба;
- ingester ожидает migrator, топики и инициализацию Keycloak;
- query API ожидает migrator и инициализацию Keycloak;
- UI ожидает healthy query API и инициализацию Keycloak;
- непрерывная нагрузка запускается только после healthy IdP и инициализации Keycloak.

Migrator создаёт схему и первоначальные временные партиции. Инициализатор топиков создаёт и настраивает `otlp-traces` и `otlp-traces.dlq`. Задание Keycloak создаёт или обновляет синтетических пользователей `demo` и `noaccess` и ограниченный ролью scope `tcs.read`.

<a id="guided-ui-journey"></a>
## Экскурсия по UI

1. Откройте **http://localhost:8080**. UI перенаправляет в Keycloak для потока Authorization Code + S256.
2. Войдите как `demo` с паролем `demo` либо со значением `DEMO_USER_PASSWORD` из `.env.local`. Этот пользователь имеет realm-роль `tcs-reader` и может получить scope `tcs.read`.
3. Скопируйте созданный `session_id` из строки JSON генератора нагрузки, содержащей **одновременно** `"scenario":"success"` и `"outcome":"completed"`:

   ```bash
   docker compose logs --no-color load-generator
   ```

   Другие сценарии намеренно добавляют отклонённый/исправленный запрос или повторное использование токена и поэтому создают более трёх трейсов. Журналы никогда не содержат пароли, OTP, исходные коды или токены; идентификатор сессии также может присутствовать в прерванном/неуспешном потоке, поэтому проверяйте оба поля, а не выбирайте любую строку с сессией. Альтернативно выполните детерминированный бизнес-поток `u-42`, описанный в README демо, и скопируйте его `sessionId`.
4. На странице поиска добавьте критерий `idp.auth_session_id` и вставьте идентификатор сессии. Поиск возвращает **T1 и T2**, но не T3.
5. Выберите определение операции `idp.login`, ключ связывания `idp.auth_session_id` и то же значение. Страница операции показывает **три полосы временной шкалы** в порядке T1, T2, T3. Откройте каждую полосу, чтобы изучить все три трейса.
6. В T2 откройте спан второго фактора IdP или account. Его детали содержат целочисленный `otp.attempt` (`1` для успешной попытки без исправления). URL трейса поддерживает глубокую ссылку вида `/traces/<trace-id>?span=<span-id>`, которая непосредственно открывает панель деталей этого спана.
7. Убедитесь, что `otp.attempt` отсутствует среди вариантов индексируемых ключей. Поиск `attr.otp.attempt=1` не возвращает трейсов, хотя атрибут остаётся видимым в сохранённых деталях спана. T2/T3 связаны значением SHA-256-хеша `oauth.authorization_code`.

Для отрицательного сценария авторизации выйдите и войдите как `noaccess` с `NOACCESS_USER_PASSWORD`. Его токен Keycloak действителен и имеет audience `tcs-api`, но ограниченный ролью scope `tcs.read` отсутствует, поэтому query API возвращает **403**. UI предоставляет путь переключения учётной записи. Отсутствующие или недействительные токены дают **401**.

<a id="business-load-generator"></a>
## Генератор бизнес-нагрузки

Корневой стек Compose по умолчанию запускает непрерывную бизнес-нагрузку. Единица «rate» — это полный поток входа, а не изолированный HTTP-запрос.

| Переменная | Значение в Compose / значение генератора по умолчанию | Контракт |
|---|---|---|
| `LOAD_RATE` | `1` / `1.0` | Операций в секунду; конечное, `0 < rate <= 10000` |
| `LOAD_WORKERS` | `2` / `2` | Число рабочих потоков; ограничивает размер очереди и пиковое число одновременно выполняемых операций; целое `1…128` |
| `LOAD_USERS` | `50` / `50` | Размер каталога синтетических пользователей; целое `1…50` |
| `LOAD_DURATION` | не задано / не задано | Необязательная длительность в секундах; если не задана, генератор работает до получения сигнала |
| `LOAD_SEED` | `42` / `0` | Целочисленное начальное значение для детерминированного выбора сценария и случайных пауз |
| `LOAD_BASE_URL` | `http://idp-service:8082` в Compose / иначе `http://localhost:8082` | Абсолютный HTTP(S) base URL без query/fragment |
| `LOAD_REQUEST_TIMEOUT` | `1.0` | Тайм-аут запроса в секундах; конечное, `0 < timeout <= 120` |

Детерминированное распределение сценариев: 80% полных успешных входов; 10% с неверным OTP и одной исправленной попыткой второго фактора; 5% с неверным паролем и новым успешным входом; 5% с полным входом и ожидаемым отклонением повторного использования одноразового кода авторизации. Пользователи выбираются из `user-000`…`user-049`; выданные сервером сессии никогда не используются совместно разными операциями.

При сетевых ошибках и HTTP 5xx на первом факторе выполняется не более трёх попыток с интервалами 50 и 100 мс. Бизнес-ответы 4xx автоматически не повторяются. Если на втором факторе или при обмене токена возникает сетевая ошибка либо HTTP 5xx, результат одноразового шага неизвестен, поэтому поток безопасно прерывается без повтора. По истечении заданной длительности, а также при SIGINT или SIGTERM генератор прекращает принимать новые операции, дожидается завершения уже принятых и присоединяет рабочие потоки.

Полезные команды управления:

```bash
# Приостановите и возобновите непрерывный процесс без ожидания завершения принятых операций.
docker compose pause load-generator
docker compose unpause load-generator

# Прекратите приём новых операций и дождитесь завершения принятых и остановки рабочих потоков.
docker compose stop load-generator

# Запустите новый процесс генератора после остановки; состояние потоков в памяти не восстанавливается.
docker compose start load-generator

# Наблюдайте безопасные JSON-счётчики операций, outcomes, сценарии и успешные идентификаторы сессий.
docker compose logs -f --no-color load-generator
```

В документированном конечном пятиминутном запуске использовалась ровно следующая команда:

```bash
docker compose stop load-generator
docker compose --profile verify run --rm --no-deps \
  -e LOAD_DURATION=300 -e LOAD_RATE=1 -e LOAD_WORKERS=2 -e LOAD_SEED=42 \
  load-generator
```

Итоговая сводка без ошибок содержит `"event":"summary"`, `operations_started=300`, `operations_completed=300` и `operations_failed=0` для этого seed/rate в финальных принятых запусках. Поля `secret_fingerprints` и `secret_fingerprint_count` содержат только SHA-256-отпечатки для полной проверки утечек, а не реестр исходных секретов. Запуск с ограниченной длительностью или остановленный по сигналу возвращает код 1, если хотя бы одна операция завершилась с ошибкой либо была прервана из-за неожиданного или неопределённого результата; иначе возвращается 0. Ошибки конфигурации возвращают код 2. Остановите фоновый генератор перед детерминированным запуском с ограниченной длительностью, чтобы их трафик не пересекался.

## Query API с настоящими токенами Keycloak

Публичный клиент — `tcs-ui`; direct-password grants отключены. Токены получаются через настоящий поток Authorization Code + S256 в realm `tcs` Keycloak. Автоматический verifier выполняет этот поток отдельно для `demo` и `noaccess` в каждом live-запуске, а затем вызывает защищённый API.

Для ручных вызовов следующие обёртки на хосте используют **ту же** реализацию `verifier.keycloak_token`, что и live-тесты. Python 3 и curl нужны только для этих ручных команд. Сами shell-обёртки не учитывались как отдельные live-проверки.

```bash
# Из корня репозитория. Не передавайте пароли в командной строке.
read -rsp 'Keycloak demo password: ' DEMO_USER_PASSWORD; echo; export DEMO_USER_PASSWORD
read -rsp 'Keycloak noaccess password: ' NOACCESS_USER_PASSWORD; echo; export NOACCESS_USER_PASSWORD

keycloak_token() {
  KEYCLOAK_URL=http://localhost:9080 PYTHONPATH="$PWD/deploy/demo/verify" \
    python3 -c 'import os, sys; from verifier import keycloak_token; print(keycloak_token(sys.argv[1], os.environ[sys.argv[2]]))' \
    "$1" "$2"
}
DEMO_TOKEN=$(keycloak_token demo DEMO_USER_PASSWORD)
NOACCESS_TOKEN=$(keycloak_token noaccess NOACCESS_USER_PASSWORD)
```

Не выводите и не фиксируйте переменные токенов. Используйте скопированный идентификатор сессии завершённого потока:

```bash
SESSION_ID='as-replace-with-copied-session-id'

# Токен читателя: ожидаются 200 и три трейса после того, как TCS догонит поток.
curl -fsS -G http://localhost:8081/api/v2/business-operations/idp.login \
  -H "Authorization: Bearer $DEMO_TOKEN" \
  --data-urlencode key=idp.auth_session_id \
  --data-urlencode "value=$SESSION_ID" | python3 -m json.tool

# Прямой поиск трейсов: ожидаются 200 с T1 и T2.
curl -fsS -G http://localhost:8081/api/v2/traces \
  -H "Authorization: Bearer $DEMO_TOKEN" \
  --data-urlencode "attr.idp.auth_session_id=$SESSION_ID" \
  --data-urlencode limit=100 | python3 -m json.tool

# Сохранено, но не индексируется: ожидаются 200 с пустым массивом traces.
curl -fsS -G http://localhost:8081/api/v2/traces \
  -H "Authorization: Bearer $DEMO_TOKEN" \
  --data-urlencode attr.otp.attempt=1 \
  --data-urlencode limit=100 | python3 -m json.tool

# Ожидаемые коды: без токена 401, неверный токен 401, действительный noaccess JWT 403.
curl -sS -o /dev/null -w 'missing: %{http_code}\n' \
  http://localhost:8081/api/v2/attribute-keys
curl -sS -o /dev/null -w 'invalid: %{http_code}\n' \
  -H 'Authorization: Bearer invalid-token' http://localhost:8081/api/v2/attribute-keys
curl -sS -o /dev/null -w 'noaccess: %{http_code}\n' \
  -H "Authorization: Bearer $NOACCESS_TOKEN" http://localhost:8081/api/v2/attribute-keys
```

Токен читателя, наблюдавшийся в каждом live-запуске, имел issuer `http://localhost:9080/realms/tcs`, audience `tcs-api` и scope `openid profile tcs.read`. API проверяет публичный issuer, получая JWKS через внутренний адрес `keycloak:8080`.

**Бизнес-токены не являются OIDC-токенами.** `POST /demo/login/token` возвращает синтетическое непрозрачное значение `at-…` для демонстрации бизнес-трассировки. Оно не подписано Keycloak и не должно использоваться как Bearer-токен query API. Аналогично, пароли Keycloak `demo`/`noaccess` относятся к учётным записям UI, а не к синтетическим бизнес-учётным данным `u-42`/`user-*`.

Канонический контракт endpoint и ProblemDetail находится в [tc-query-api.openapi.yaml](tcs-v2/tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml).

## Проверенные проверки и live-доказательства

### Быстрые статические/unit-проверки

Финальная приёмка Phase 7-0 независимо повторно запустила следующие команды:

```bash
python3 -B -m unittest discover -s deploy/demo/load-generator -v
python3 -B -m unittest discover -s deploy/demo/verify -v
```

Принятый результат: прошли **17/17 тестов генератора нагрузки** и **14/14 тестов verifier/evidence**. Общее число verifier/evidence включает **10/10 тестов контракта Compose** плюс проверки секретов и происхождения исходного кода; набор генератора включает ограниченный реальный loopback HTTP smoke и точную проверку сводки отпечатков секретов. Для этих двух команд live-сервисы не нужны.

### Полная проверка браузера, DLQ, сбоя и нагрузки в реальном стеке

Используйте готовый скрипт-обёртку, а не отдельные команды, дающие лишь частичное доказательство:

```bash
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-complete/run1
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-complete/run2
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7-complete/run3
```

Для новой проверки указывайте отдельный, ещё не существующий каталог доказательств для каждого запуска. Финальная принятая последовательность использовала три указанных выше пути `/tmp/tcs-live-phase7-complete/run{1,2,3}`, соединённые `&&`; общий код выхода был 0, а полное время работы скрипта-обёртки — 1471.217 секунды. Каждый запуск выполняет холодный `down -v`, собирает все девять локальных образов, запускает стек, дожидается работоспособности сервисов и завершения заданий, сохраняет сводку первоначальной фоновой нагрузки и останавливает её, а затем выполняет следующие реальные проверки:

```bash
docker compose --profile verify run --rm --no-deps verifier workflow
cd opentelemetry-demo/ui-e2e
npm ci
npx playwright install chromium
npm test
cd ../..
docker compose pause postgres
docker compose unpause postgres
docker compose --profile verify run --rm --no-deps \
  -e LOAD_DURATION=300 -e LOAD_RATE=1 -e LOAD_WORKERS=2 -e LOAD_SEED=42 load-generator
```

Дополнительно `live_smoke.py` использует настоящие консольные команды Kafka producer/consumer и consumer-group, а также PostgreSQL `psql`. Тест Playwright представляет собой один сценарий headless Chromium без повторов против реальных UI и Keycloak — без MSW, поддельного issuer токенов или сервера-заглушки. Ему требуются переменные workflow/session/span, предоставляемые скриптом-обёрткой; запуск простого `npm test` без этого окружения не является поддерживаемой процедурой проверки реального стека.

`run-live.sh` устанавливает `COMPOSE_PROJECT_NAME=tcs-phase7-live`, отключает загрузку `.env` и создаёт временные пароли для любого отсутствующего обязательного значения. Его trap EXIT/INT/TERM и блок Python `finally` возобновляют работу PostgreSQL и удаляют только контейнеры, тома и сети этого проекта. Файлы доказательств и локальные образы остаются для изучения.

**Актуальный frozen-tree прогон текущих ревизий.** Каталог `/tmp/tcs-live-functional-final-clean/`: **PASS**, L-08…L-12, 88 файлов доказательств, evidence SHA-256 `dc8c5a89f739f638f098413bfd8aad76cfa6ca9948968e5b36f642cb4893dd9e`, `run.json` SHA-256 `18412adb6b477f887ded0ad305fb5befe16dc8794cdce6d98a2c61917a655571`. Root `0cc678e67eb69c72ae71e76483c62d63983cba30` и demo `a556f9bb2e2809a2c950c2cd1a55cacfec8a7867` имеют одинаковые source-tree хеши в начале и конце. Конечная нагрузка завершила **300/300 операций без ошибок** за 306,186 секунды; максимальный lag 17, финальный 0. Объединение содержит 769 отпечатков секретов; 3 979 токенов журналов и 51 298 текстовых значений БД дали ноль совпадений. Все девять долгоживущих сервисов остались healthy, без перезапусков/OOM; ресурсы Compose очищены.

Финальные принятые доказательства Phase 7-0 из `agent/orchestration/reports/7-live-complete.md`, независимо пересчитанные финальным ревью и приёмкой:

| Запуск | Результат / прошло секунд | Evidence SHA-256 | `run.json` SHA-256 | Объединение отпечатков секретов |
|---|---|---|---|---:|
| 1 | PASS, L-08…L-12 / 483.355 | `8f38624406c3b3b067afffbc3f4471d8a078808756a852b7b26ab620544c91db` | `e9136142db1a460bcc6875a1a289287d9bf8b4296b6b8c06bdf44bb60f61e983` | **769** |
| 2 | PASS, L-08…L-12 / 482.608 | `c0b2e40ebe2cea7d7cfa84e3566c6744238dad95c38500d64c0d90784c0ded0f` | `67ead030ac88f98e19603e34754778330415898acb9020bf1deed2461d87e814` | **771** |
| 3 | PASS, L-08…L-12 / 495.741 | `7de9ef6558afc11b68f4df0237de70cb04c34f7d49bb9ec6294109550981a357` | `2db80d4cb502bff6381ba5ffb6c50cd5d28375d4f99ad374df2eecdde906fffc` | **769** |

Финальные доказательства находятся в `/tmp/tcs-live-phase7-complete/run{1,2,3}/`, включая `run.json` и `source-provenance.json` каждого запуска. Каждое дерево исходного кода было идентичным в начале/конце и во всех трёх запусках. Дайджест доказательств из 88 файлов и хеш `run.json` каждого запуска были независимо пересчитаны приёмочной проверкой.

Ожидаемые доказательства, а не только успешный код выхода процесса:

- **L-08:** ровно три полных трейса; ожидаемые сервисы и корни IdP; связывание по сессии/хешу кода; `otp.attempt` сохранён, но не индексируется; реальные claims токена; 200/401/403 и положительная/отрицательная проверки CORS.
- **L-09:** один реальный Chromium-сценарий прошёл без ошибок браузера/JS, с тремя полосами, всеми тремя трейсами и панелью спана T2, открытой глубокой ссылкой.
- **L-10:** действительно недействительный protobuf сохраняет исходные key/value в реальном DLQ с `tcs-dlq-reason:UNDECODABLE`, заголовками исходной партиции/offset, увеличенной метрикой `dead_letter` и успешным последующим приёмом записей.
- **L-11:** приостановка PostgreSQL дала отставание **11/1/11** в запусках 1/2/3 и ограниченные по времени ответы без данных; после восстановления обнаружились ровно три трейса и 13 строк с 13 уникальными парами `(trace_id, span_id)`, отставание вернулось к 0, потери offset не было.
- **L-12:** каждый запуск с ограниченной длительностью завершил 300/300 операций без ошибок. Длительности составили **301.844/307.525/306.084 секунды**; максимальное измеренное отставание составило **0/16/28** при установленном ограничении 500, финальное отставание — 0. Все девять оставшихся долгоживущих сервисов сохраняли статус healthy, без перезапусков и OOM.
- **Полные доказательства по секретам:** остановленный первоначальный фоновый генератор предоставил 32/36/32 отпечатка из 8/9/8 успешных операций. Verifier объединил `initial_background ∪ finite_load ∪ verifier_flows` перед обоими сканированиями, получив указанные выше объединения **769/771/769**. Токенизированные сканирования журналов и сканирования всех текстовых значений PostgreSQL не выявили совпадений с секретами ни в одном запуске; строк с секретными атрибутами и некорректными хешами кода также не обнаружено, реестр исходных секретов не сохранялся.

## Разработка

Образы для выполнения не используют каталог `target` или локальный Maven-репозиторий хоста. Для разработки исходного кода установите Java 25 и Maven для TCS; для демо используйте Maven Wrapper. Node.js/npm нужны для работы с UI, а Python 3 — для инструментов проверки на стандартной библиотеке.

### Starter, parent и реактор TCS

Демо разрешает snapshot-артефакты TCS из локального Maven-репозитория. Полный сквозной тест `IdpLoginE2EIT` запускает настоящие ingester и Query API вместе с тремя бизнес-приложениями, поэтому перед сборкой демо установите **starter, ingester, Query API, test-infra и их общий parent `trace-collector`**:

```bash
cd tcs-v2
mvn install -pl otlp-kafka-export-tracing-starter,tc-ingester,tc-query-api,tc-test-infra -am -DskipTests -Djacoco.skip=true
mvn verify
```

Установка с `-DskipTests` только подготавливает локальные зависимости и не заменяет проверку. `mvn verify` запускает unit-тесты домена, полноконтекстные интеграционные тесты с Testcontainers PostgreSQL/Kafka, Spotless и JaCoCo. Поэтому Docker необходим для полного verify реактора TCS. Финальная приёмка Phase 7-0 независимо зафиксировала **365 тестов, 0 failures/errors/skips**, все три JaCoCo-проверки и чистый Spotless во всех девяти модулях. После добавления Collector E2E текущий полный reactor также успешен: **366 тестов**. Для форматирования запустите `mvn spotless:apply`.

### Демо из трёх модулей

```bash
cd opentelemetry-demo
./mvnw verify
```

Текущая проверка демо — **28/28 тестов, 0 failures/errors/skips**: 3 Surefire-теста плюс 25 интеграционных Failsafe-тестов (IdP 12, account 8, audit 5). Общее число IdP включает регрессии атомарности второго фактора, привязки к issuing-client и настоящий `IdpLoginE2EIT` с пятью приложениями, Kafka/PostgreSQL и защищённым Query API. Команда также запускает Spotless, JaCoCo, упаковку test-JAR и повторную упаковку исполняемых JAR. Изолированный `clean package -DskipTests` и no-cache Docker build IdP отдельно проверяют чистый путь сборки. Используйте `./mvnw spotless:apply` перед verify при форматировании изменений Java.

### TCS UI

```bash
cd tcs-v2/tc-ui
npm ci
npm run generate-api
npm run typecheck
npm test
npx playwright install chromium
npm run test:e2e
npm run test:a11y
npm run build
```

Финальная приёмка Phase 7-0 независимо повторно запустила **37/37 Vitest-тестов в 7 файлах**, **6/6 Chromium-тестов**, успешные typecheck/generation/build и проверку доступности Lighthouse **100/100/100** для поиска, трейса с открытой панелью и экрана операции. `test:e2e` и Lighthouse используют тестовое приложение UI на MSW; это детерминированные component/E2E-проверки, которые не заменяют отдельный сценарий с настоящим Keycloak в `opentelemetry-demo/ui-e2e`. `build` повторно генерирует типы API из зафиксированного OpenAPI YAML перед запуском TypeScript и Vite.

## Диагностика

Все команды проверки ниже выполняются из корня репозитория. Они не выводят `.env` и не передают пароли суперпользователя PostgreSQL в командной строке.

### Журналы, работоспособность и метрики

```bash
docker compose ps -a
docker compose logs --no-color --tail=200 ingester query-api idp-service account-service audit-service
docker compose logs --no-color kafka-init migrator keycloak-init
curl -fsS http://localhost:8081/actuator/health
curl -fsS http://localhost:8082/actuator/health

# Health/metrics ingester намеренно внутренние и не публикуются на хост.
docker compose exec -T ingester wget -qO- http://127.0.0.1:8080/actuator/health
docker compose exec -T ingester wget -qO- http://127.0.0.1:8080/actuator/prometheus
```

Проверка DLQ в реальном стеке читает `tcs_ingest_records_total{outcome="dead_letter",…}` из endpoint Prometheus. Endpoint состояния query API общедоступен; `/api/**` остаётся защищённым.

### PostgreSQL

Используйте существующее окружение базы данных/пользователя контейнера, не выводя его:

```bash
docker compose exec -T postgres sh -c \
  'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -c "SELECT count(*) AS spans FROM tc.span;"'
docker compose exec -T postgres sh -c \
  'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -c "SELECT key, count(*) FROM tc.trace_attribute GROUP BY key ORDER BY key;"'
```

Для конкретной восстановленной операции verifier сравнивает общее число строк спанов с `count(DISTINCT (trace_id, span_id))`; равенство доказывает отсутствие дубликатов логических спанов после восстановления. Не выполняйте широкие запросы, содержащие пароли, OTP, исходные коды или токены.

### Kafka, lag и DLQ

```bash
docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server 127.0.0.1:9092 --describe
docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server 127.0.0.1:9092 --describe --group tc-ingester

docker compose exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server 127.0.0.1:9092 --topic otlp-traces.dlq \
  --from-beginning --max-messages 1 --timeout-ms 20000 \
  --property print.key=true --property print.value=true --property print.headers=true \
  --property 'key.separator=|'
```

Проверка повреждённой записи в реальном стеке записывает уникальную ASCII-запись, начинающуюся с `not-protobuf-`, в `otlp-traces`, а затем читает её из DLQ приведённой выше командой consumer. Используются следующие точные команды producer и получения метрики:

```bash
# Stdin producer: <32-lowercase-hex-key> TAB not-protobuf-<unique-suffix> NEWLINE.
docker compose exec -T kafka /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server 127.0.0.1:9092 --topic otlp-traces \
  --property parse.key=true --property $'key.separator=\t'

docker compose --profile verify run --rm --no-deps verifier metric
```

Скрипт-обёртка неинтерактивно передаёт уникальный ввод и проверяет исходные байты, заголовки, рост метрики и последующий полный поток; producer сам по себе является только диагностической командой. Kafka может предупреждать, что `--property` устарел в пользу `--formatter-property`; отчёт 7-live отделяет это предупреждение инструмента от результатов проверок.

### Учебный сбой PostgreSQL

Поддерживаемый способ учебной проверки сбоя — полный скрипт-обёртка `run-live.sh`; его traps обязательны для автоматических запусков. Используются следующие точные команды:

```bash
docker compose pause postgres
docker compose --profile verify run --rm --no-deps verifier login
# Опрашивайте lag и выполните два ограниченных вызова assert-absent; не ожидайте обычный 404 во время паузы.
docker compose unpause postgres
# Затем verifier ожидает ровно три восстановленных трейса и проверяет уникальность спанов и нулевое отставание.
```

Если PostgreSQL приостанавливается вручную по любой причине, сначала установите EXIT trap и всегда возобновляйте работу:

```bash
cleanup_postgres() { docker compose unpause postgres >/dev/null 2>&1 || true; }
trap cleanup_postgres EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
docker compose pause postgres
# Выполните здесь ограниченную диагностику.
docker compose unpause postgres
trap - EXIT INT TERM
```

Ожидается, что запрос во время паузы завершится по тайм-ауту или вернёт ограниченный результат без данных, а не обязательно 404. Корректность подтверждается полным восстановлением трейсов, уникальностью спанов и нулевым отставанием Kafka.

### Распространённые сбои

| Симптом | Проверки и исправление |
|---|---|
| Compose сообщает, что обязательная переменная не задана | Убедитесь, что команда выполняется из корня репозитория и готовый `.env` существует. При использовании `.env.local` запустите `./start-demo.sh` либо передайте Compose оба файла: `--env-file .env --env-file .env.local`. |
| Привязка loopback не удаётся на 8080/8081/8082/9080 | Остановите процесс/контейнер, использующий порт. Устаревший поток вложенного Compose только для Kafka удалён; используйте корневой стек и не запускайте рядом второй брокер host-9092. |
| Bootstrap-задание не находится в `Exited (0)` | Изучите журналы этого задания и сервиса, от состояния которого оно зависит. Не запускайте зависимые сервисы вручную и не считайте такой обход корректным холодным запуском; устраните первопричину и пересоздайте стек. |
| Вход/callback UI не удаётся | Используйте именно `localhost`, а не `127.0.0.1`, порт 9080 для Keycloak и порт 8080 для UI. Зарегистрированный callback — `http://localhost:8080/auth/callback`. Проверьте выбранный пароль пользователя и журналы `keycloak-init`. |
| API возвращает 401 | Получите новый настоящий Keycloak JWT через Authorization Code + S256; синтетический бизнес-токен `at-…` здесь недействителен. |
| API возвращает 403 для `noaccess` | Это ожидается: действительные issuer/audience, но нет ограниченного ролью scope `tcs.read`. Используйте `demo` для доступа читателя. |
| Поиск не находит новую операцию | Дождитесь экспорта и обработки записей (verifier ожидает до 120 секунд), убедитесь, что все сервисы и задания успешно работают, изучите результаты генератора, журналы ingester, топологию топиков и отставание `tc-ingester`. Помните об одночасовом окне хранения TCS. |
| CORS не работает | Разрешён ровно один UI origin — `http://localhost:8080`. Другие origins не получают заголовок разрешения origin; отрицательная проверка в реальном стеке вернула 403. |
| Контейнеры перезапускаются, завершаются по OOM или холодные сборки исчерпывают ресурсы | Проверьте `docker compose ps -a` и ресурсы, выделенные Docker Desktop. Увеличьте CPU/RAM/диск до рекомендуемых значений или выше; не представляйте запуск с недостаточными ресурсами как нагрузочный эталонный тест. |
| Состояние кажется устаревшим после изменения конфигурации/учётных данных | Используйте `docker compose down -v --remove-orphans`, если намеренное уничтожение демо-базы PostgreSQL допустимо (данные контейнера Kafka удаляются любым `down`), затем снова выполните холодный запуск. |

## Безопасность, хранение и очистка

Это **локальное демо с синтетическими данными**, а не производственное развёртывание:

- Файл `.env` намеренно содержит общедоступные демонстрационные пароли и хранится в Git. Не используйте эти значения вне изолированного локального стенда; личные переопределения держите в игнорируемом `.env.local`.
- Настройки HTTP и hostname Keycloak рассчитаны только на loopback; TLS, внешнее резервирование и производственное управление жизненным циклом учётных записей отсутствуют.
- Kafka — один внутренний узел KRaft с replication factor 1 и без аутентификации клиентов. PostgreSQL не публикуется на хост. Роли базы данных приложений имеют минимальные привилегии; только migrator получает владение схемой через `tc_owner`.
- UI использует публичный OIDC-клиент с Authorization Code + S256. `tcs.read` ограничен ролью `tcs-reader`; проверяются audience `tcs-api` и issuer.
- Образы JVM и Python работают от имени non-root UID/GID 10001. Сервисы имеют ограничения CPU/памяти и параметр `no-new-privileges`; Docker socket не монтируется, и ни один сервис не является привилегированным.
- Бизнес-пользователи, пароли, OTP, коды авторизации и токены `at-…` синтетические. Account хранит в каталоге только хеши паролей/OTP; IdP хранит в состоянии входа только хеши кодов авторизации. Исходные секреты должны оставаться вне трейсов, журналов, доказательств и git.
- Сессии IdP, состояние кодов IdP и события audit находятся в памяти и ограничены 1,000 записей каждое. Перезапуск бизнес-сервиса теряет это состояние; запуск остановленного генератора создаёт новый процесс, а не возобновляет состояние потоков.
- TCS хранит данные трейсов **один час** и поддерживает временные партиции. Срок хранения топиков Kafka независимо по умолчанию равен **шести часам** (`KAFKA_TOPIC_RETENTION_MS=21600000`); срок хранения топиков не расширяет окно запросов TCS.
- Результаты пятиминутного нагрузочного теста подтверждают корректность и ограниченность работы только при этом профиле. Они не являются производственным бенчмарком и не определяют предельную ёмкость системы.

Остановка в сравнении с уничтожением:

```bash
# Остановить/удалить контейнеры и сети, сохранив именованные volumes и локальные образы.
# Именованный volume PostgreSQL сохраняется; данные внутри контейнера Kafka — нет.
docker compose down --remove-orphans

# Также удалить именованные volumes этого проекта, включая базу данных PostgreSQL.
# Данные контейнера Kafka уже удалены вместе с его контейнером.
docker compose down -v --remove-orphans
```

Скрипт-обёртка реальных запусков всегда выполняет разрушительный `down -v` для изолированного проекта `tcs-phase7-live`. Он намеренно оставляет доказательства и локальные образы. Удаляйте доказательства только после сохранения необходимых данных отчёта:

```bash
rm -rf /tmp/tcs-live-phase7-complete
```

Созданные артефакты разработки можно удалить, когда они больше не нужны:

```bash
cd tcs-v2 && mvn clean
cd ../opentelemetry-demo && ./mvnw clean
rm -rf ui-e2e/node_modules ui-e2e/test-results
cd ../tcs-v2/tc-ui
rm -rf node_modules dist .lighthouse test-results public/mockServiceWorker.js src/api/generated
```

`src/api/generated` повторно создаётся командами `npm run generate-api` или `npm run build`. Локальный `.env.local` можно удалить отдельно, если переопределения больше не нужны; общедоступный демонстрационный `.env` входит в репозиторий. Локальные образы Docker также сохраняются обоими обычными путями очистки; при необходимости освобождения диска удаляйте только явно названные образы демо, а не запускайте широкий Docker prune.

## Ссылки на результаты выполнения

- `agent/orchestration/reports/7-functional-final.md` — итоговый **ACCEPT**, frozen-tree live **PASS**, ревизии, хеши и все функциональные доказательства.
- `agent/orchestration/reports/7-1-e2e.md` — пять настоящих приложений в Java E2E, **28/28** тестов, чистый `package` и no-cache Docker build.
- `agent/orchestration/reports/7-2-collector.md` — декодирование текущей записи starter настоящим OpenTelemetry Collector.
- `agent/orchestration/reports/7-3-retention.md` — усиленный retention drill на реальном времени с доказательствами границы и cleanup.
- `agent/orchestration/reports/7-infra.md` — контракт Compose/инфраструктуры и проверки образов.
- `agent/orchestration/reports/7-java-review-fix.md` — атомарный второй фактор, привязка issuing-client и финальная проверка демо **27/27**.
- `agent/orchestration/reports/7-review-fix.md` — полное покрытие секретов/происхождения, **17/17** тестов генератора и финальные исправления набора verifier/evidence (принято как **14/14**).
- `agent/orchestration/reports/7-live-complete.md` — три финальных успешных холодных запуска L-08…L-12, происхождение исходного кода, пути/хеши доказательств и объединения отпечатков **769/771/769**.
- `agent/orchestration/reports/7-final-review.md` — независимый **APPROVE**.
- `agent/orchestration/reports/7-acceptance.md` — **ACCEPT**, независимо повторно запущенные проверки сборки/тестов/UI, пересчитанные доказательства и финальная проверка очистки.
- `agent/orchestration/reports/6-acceptance.md` — первоначально принятые **37 unit / 6 Chromium / Lighthouse 100×3** проверки UI, повторно запущенные также приёмкой Phase 7-0.
