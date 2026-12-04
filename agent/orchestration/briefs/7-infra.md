# Задание 7-infra — инфраструктура и контракт Compose фазы 7-0

## Цель

Реализовать корневую полностековую инфраструктуру независимо от разрабатываемых demo API и UI. Начать с красных статических Compose-тестов L-07, затем реализовать. Не изменять бизнес-модули `opentelemetry-demo` или `tc-ui`.

## Область работ

1. Корневые `docker-compose.yml`, `.env.example`, `.dockerignore` и необходимые исключения `.gitignore`. Сам `.env` никогда нельзя читать/коммитить; только документированные placeholders в `.env.example`.
2. Параметризованные JVM Dockerfiles для приложений TCS и трёх модулей demo. Сборки должны включать/устанавливать starter и его parent POM и использовать фактические Boot jar classifiers/layout. Никакой зависимости от уже существующего local target в чистой сборке.
3. PostgreSQL 18.7 role/schema bootstrap с безопасным использованием password variables; Kafka 4.2.2 с выключенным auto-create и init job для `otlp-traces`/`otlp-traces.dlq` (3 partitions, RF=1, явный retention); migrator выполняется до exit 0 и создаёт первые partitions.
4. Keycloak realm `tcs`: публичный `tcs-ui` Authorization Code+S256 client с точными localhost redirect/silent/logout URLs, `tcs.read` scope, ограниченный ролью `tcs-reader`, demo/noaccess users, инициализируемые из обязательных environment passwords, audience `tcs-api`. Публичный issuer localhost:9080; query-api использует явный внутренний JWKS URL без ослабления issuer validation. Добавить точечное исправление startup/token validation только если Boot иначе пытается выполнить container-side public discovery; протестировать его.
5. Services/networks: postgres, kafka, kafka-init, migrator, ingester, query-api, keycloak, keycloak-init, idp/account/audit (placeholders build args, соответствующие трём модулям), tc-ui, load-generator image placeholder, optional verifier profile. Правильный health-gated dependency order и UTC/settings. Ingester concurrency 3; demo CORS только http://localhost:8080; ни одно приложение не использует DB superuser.
6. Публиковать только loopback UI 8080, query 8081, idp 8082, Keycloak 9080. Не публиковать PostgreSQL/Kafka/ingester/account/audit. Health checks с deadlines; никаких Docker socket mounts. Compose-native ограничения CPU/memory и уменьшенные pools/JVM options по плану.
7. **L-07 test first:** `deploy/demo/verify/test_compose_contract.py` (stdlib + `docker compose config --format json`, без зависимости PyYAML) доказывает ровно три сервиса `demo.role=business`, необходимые images/health/dependencies/ports/networks/security/отсутствие committed secrets. Запустить красным до Compose, затем зелёным. Добавить проверки синтаксиса shell scripts.
8. Пока не запускать полный stack: demo artifacts ещё разрабатываются. Собирать только узконаправленные infrastructure/images, если их можно собрать независимо; сообщить всё ожидающее demo. Никаких README/KB/commit/фаз 7-1…7-6.

## Отчёт

Записать `agent/orchestration/reports/7-infra.md` с доказательствами красного/зелёного L-07, files, решением internal-JWKS, image/static verification и оставшимися live dependencies. Вернуть дословно.
