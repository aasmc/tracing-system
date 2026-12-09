# CLAUDE.md

Этот файл содержит руководство для Claude Code (claude.ai/code) при работе с кодом в этом репозитории.

Автономность (постоянная инструкция пользователя, 2026-12-03): выполнять оставшийся план реализации без обязательного утверждения каждого этапа пользователем. Независимое ревью кода, приёмка, проверка и коммиты остаются обязательными автоматическими контрольными этапами; останавливаться только при возникновении реального внешнего препятствия или после завершения плана.

Приоритет (уточнение пользователя, 2026-12-04): полноценное демо и готовность функциональности. Failover, production HA/TLS/RBAC setup, profile-M benchmarks, Helm/Grafana и snapshot restore в текущий объём не входят; не возобновлять их без отдельного явного указания пользователя. Локальный одноузловый OpenSearch runbook находится в `deploy/opensearch/runbook.md`.

## Структура

Корень является git-репозиторием (ветка `v2`). Игнорируется только независимый sibling `otlp-kafka-export-tracing-starter/` v1; `opentelemetry-demo/` отслеживается тем же git и не имеет собственного HEAD. Корень содержит два реактора Trace Collector System (TCS) и независимые Maven-проекты (Spring Boot 4.1.x, Java 25, Jackson 3 под `tools.jackson.*`):

- `tcs-v2/` — **текущий** реактор TCS (`ru.aasmc:trace-collector:0.1.0-SNAPSHOT`, `pom.xml` + `tc-*/`), backend, потребляющий топик `otlp-traces` и хранящий данные только в OpenSearch. Модули `tc-schema-changelog`, `tc-schema-migrator` и JDBC-зависимости удалены в Task 8.1; provisioning выполняет `tc-opensearch-migrator`. Проектная документация: `agent/design-v2/01…08`; исторические планы: `09-implementation-plan.md`, `10-analytics-and-important-traces-plan.md` и `11-opensearch-migration-plan.md`. Принятая проверка Task 8.1: TCS 513 тестов, demo 12, Python 25, UI 74. HA, profile-M и production sizing остаются отложенными.
- `tcs-v1/` — заменённый реактор v1, замороженный на этапе 2d-2b (`agent/design-v1/01…09`). Не разрабатывать его дальше; это источник повторно используемого кода и тестов.

Два проекта ниже (кроме starter v2, который является модулем `tcs-v2`) **не** являются модулями реактора.

- `tcs-v2/otlp-kafka-export-tracing-starter/` — **текущий** starter (0.1.0-SNAPSHOT), модуль реактора v2: экспортирует спаны в Kafka как OTLP/protobuf. Его README является контрактом записей.
- `otlp-kafka-export-tracing-starter/` — starter v1 (0.0.1-SNAPSHOT, пользовательский JSON `TraceMessage`), заморожен; больше ничем не используется.
- `opentelemetry-demo/` — независимый Maven-проект в том же git-репозитории, ровно с тремя бизнес-сервисами (`idp-service`, `account-service`, `audit-service`), использующими starter `ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0-SNAPSHOT`. IdP предоставляет `POST /demo/login/{first-factor,second-factor,token}`. Полный Docker Compose находится в корне; отдельного Compose и отдельного git HEAD в демо нет.
- `agent/` — проектная документация TCS: `design-v2/` (текущая: OTLP без дополнительных преобразований, хранение один час, без обогащения) и `design-v1/` (заменённая), каждая с документами 01…08 и планом реализации 09 на основе TDD. v1 заменила более ранние русскоязычные отчёты (ранее `opentelemetry-demo/reports/`).

## Команды

```bash
# Реактор TCS v2. Требуется Docker: *IT используют Testcontainers (opensearchproject/opensearch:3.10.1, apache/kafka:4.2.2)
cd tcs-v2
mvn verify                                             # surefire *Test (tc-domain), failsafe *IT, проверка Spotless, JaCoCo
mvn spotless:apply                                     # форматирование (Palantir Java Format); verify падает на неотформатированном коде
mvn verify -pl tc-test-infra -Dit.test=WireMockIT      # один класс интеграционного теста
```

Правила тестирования TCS: тесты `tc-domain` представляют собой обычные JUnit-тесты (`*Test`, без Spring); остальные тесты — полноконтекстные `@SpringBootTest` с именем `*IT`, использующие вариант `@TcIntegrationTest` соответствующего модуля из `tc-test-infra` (`ru.aasmc.tracing.testinfra`); `@MockitoBean` запрещён; OpenSearch/Kafka используются только через Testcontainers, внешний HTTP — только через WireMock. Компилятор работает с `-Werror`.

Правила кода: писать только то, что требуется текущему тесту или вызывающей стороне (KISS, DRY, YAGNI). Javadoc должен быть самодостаточным — никогда не ссылаться на ADR, разделы проектной документации, варианты использования или пункты плана; не включать идентификаторы тестов в `@DisplayName`. Комментарии и Javadoc пишутся на русском; **предназначенные пользователю README, руководства и проектные документы (design docs) также должны быть написаны на качественном русском, без машинных калек. Внутренние промежуточные документы и материалы оркестрации, включая reports и briefs, могут быть на английском**. Идентификаторы, журналы и сообщения исключений остаются английскими. Эти правила применяются также к тестам и тестовой инфраструктуре: внедрение через конструктор, запрет `Optional` в параметрах, полях и компонентах record, использование многострочных текстовых блоков. JDBC/Liquibase/PostgreSQL в текущем runtime и тестовом classpath отсутствуют. OpenSearch-запись использует deterministic Bulk/create и realtime GET для дублей, чтение — короткоживущий PIT, координацию — CAS/fencing. Полный список общих соглашений: `agent/orchestration/CONVENTIONS.md`.

Только `opentelemetry-demo` имеет Maven Wrapper; starter собирается системным `mvn` (или `../opentelemetry-demo/mvnw -f pom.xml`).

```bash
# Starter и TCS-зависимости E2E (v2, из tcs-v2/): тесты и установка в ~/.m2 с parent POM перед сборкой демо
mvn verify -pl otlp-kafka-export-tracing-starter
mvn install -pl otlp-kafka-export-tracing-starter,tc-ingester,tc-query-api,tc-test-infra -am -DskipTests -Djacoco.skip=true
mvn test -pl otlp-kafka-export-tracing-starter -Dtest=KafkaSpanExporterTests             # один класс теста
mvn test -pl otlp-kafka-export-tracing-starter -Dtest=KafkaSpanExporterTests#methodName  # один метод теста

# Parent демо + ровно три бизнес-модуля (IdP, account, audit)
cd opentelemetry-demo
./mvnw verify                                          # Surefire + Failsafe, Spotless, JaCoCo, jars
./mvnw spotless:apply

# Полный стек Compose и изолированная live-проверка (из корня репозитория)
cd ..
docker compose up --build -d
deploy/demo/verify/run-live.sh /tmp/tcs-live-phase7    # новый каталог доказательств; traps очищают собственный проект
```

Тестам starter (`*Tests`, surefire) брокер не требуется: используется `ApplicationContextRunner` с недоступным bootstrap server или `RecordingKafkaTemplate` поверх `MockProducer` Kafka.

## Архитектура starter (v2)

Весь код находится в `ru.aasmc.tracing.starter` (`tcs-v2/otlp-kafka-export-tracing-starter`). Поток охватывает несколько файлов:

1. **`OtlpKafkaTracingEnvironmentListener`** (регистрируется через `META-INF/spring.factories`, выполняется при `ApplicationEnvironmentPreparedEvent`) — когда `tcs.tracing.enabled` равен true (по умолчанию), добавляет источник свойств с самым низким приоритетом, содержащий `management.tracing.export.otlp.enabled=false` (отключает встроенный OTLP-экспортёр Boot) и `management.tracing.sampling.probability=1.0`.
2. **`OtlpKafkaTracingAutoConfiguration`** (регистрируется через `AutoConfiguration.imports`) — bean `KafkaSpanExporter` (создаётся при включённом `tcs.tracing.enabled`) с producer, которым он владеет и который закрывает при завершении работы. Producer намеренно не объявлен bean, чтобы жизненный цикл Spring не остановил его перед последним экспортом. Также регистрируются `SearchableAttributeKeys` и статический инфраструктурный `traceAttributeAdvisor`, который всегда включён. Собственный `BatchSpanProcessor` Spring Boot передаёт спаны экспортёру (пакетная обработка через `management.opentelemetry.tracing.export.*`); starter не регистрирует processor. Любой из этих bean-компонентов не создаётся, если приложение определяет собственный.
3. **`OtlpKafkaTracingProperties`** — префикс `tcs.tracing` (Boot 4 объявляет устаревшими `management.otlp.tracing.*`): `enabled`, `topic` (по умолчанию `otlp-traces`), `searchable-attribute-keys` и `kafka.*` с полным набором вложенных свойств `KafkaProperties`, независимых от `spring.kafka.*` (идемпотентность, `acks=all`, максимум повторов, `max.block.ms=5000`).
4. **`KafkaSpanExporter`** + **`OtlpTraceRequestEncoder`** — контракт записей: одна запись на трейс в каждом пакете, key = trace id (32 hex-символа в нижнем регистре), value = OTLP/protobuf `ExportTraceServiceRequest`, кодируемый внутренним `TraceRequestMarshaler` SDK, один заголовок `tcs-searchable-attribute` на каждый присутствующий индексируемый ключ. `OtlpTraceRequestEncoderTests` выполняет декодирование с `opentelemetry-proto` и проверяет совместимость при изменениях SDK. Изменение этого контракта меняет данные, которые декодирует `tc-ingester`.
5. **`SearchableAttributeKeys`** — потокобезопасное множество ключей: настроенные ключи, `management.tracing.baggage.tag-fields` и ключи, зарегистрированные перехватчиком.
6. **`@TraceAttribute` (повторяемая) / `@TraceAttributes` + `TraceAttributeInterceptor`** — advisor (не `@Aspect`: `@annotation` AspectJ не видит аннотации, объявленные в интерфейсах) с `AnnotationMatchingPointcut(…, checkInherited = true)`. После нормального возврата вычисляет SpEL (root = result, `#result`, `#paramName`, `#p0`/`#a0`, `#args`) и устанавливает типизированные атрибуты на `Span.current()`; индексируемые ключи регистрируются. Ошибки вычисления записываются в журнал и никогда не выбрасываются вызывающей стороне.
