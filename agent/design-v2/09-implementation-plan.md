# 09 — TCS v2: план реализации (через тестирование, слой за слоем)

**Связанные документы:** [01](01-technology-overview.md) · [02](02-high-level-design.md) · [03](03-low-level-design.md) · [04](04-storage-design.md) · [05](05-domain-model.md) · [06](06-use-cases.md) · [07](07-sequence-diagrams.md) · [08](08-er-diagrams.md) · [план v1](../design-v1/09-implementation-plan.md)

Этот план превращает проект v2 в реализацию, разрабатываемую через тесты. Он является контрольным списком: каждый шаг заканчивается чекбоксами, все из которых должны быть отмечены до начала следующего шага. В нём повторно используются основные правила v1 и инфраструктура фазы 0, уже существующая в репозитории.

---

## 0. Основные правила

### 0.1 Цикл TDD на слой (без изменений от v1)

| Шаг | Название | Результат | Когда выполнен |
|---|---|---|---|
| **a** | Спроектировать интерфейсы и их API | Интерфейсы, record, sealed-результаты, коды ошибок, контракты Javadoc; для REST — документ OpenAPI | Проверено против 03/04/05; компилируется; тела только `throw new UnsupportedOperationException()` |
| **b** | Подготовить тестовую модель | Builder, object mother, данные сценариев (IdP T1/T2/T3), фабрики записей OTLP | Компилируется; повторно используется тестами этого и более высоких слоёв |
| **c** | Написать тесты (red) | Тесты для каждого контракта шага a | Все компилируются и **падают по правильной причине** |
| **d** | Реализовать (green) | Production-код | Все тесты слоя и нижележащих слоёв проходят |
| **e** | Отрефакторить и пройти gate | Чистый код, обновлённая документация | Контрольный список gate отмечен |

У каждого production-класса есть собственный тестовый класс; падающий тест пишется и запускается в red до кода, который заставит его пройти.

### 0.2 Порядок

```mermaid
flowchart LR
    P0["Phase 0<br/>Reset to v2,<br/>spike"] --> PS["Phase S<br/>Starter v2"]
    PS --> L1["Phase 1<br/>Domain"]
    L1 --> L2["Phase 2<br/>Data"]
    L2 --> L3["Phase 3<br/>Application"]
    L3 --> L4["Phase 4<br/>Messaging and<br/>scheduling"]
    L4 --> L5["Phase 5<br/>REST API"]
    L5 --> L6["Phase 6<br/>UI"]
    L6 --> L7["Phase 7<br/>E2E, performance,<br/>deployment"]
```

Стартер идёт первым, потому что он определяет контракт передачи, на котором строятся тесты инжестора: результат фазы S (реальные байты OTLP с заголовками) становится эталонным входом фаз 3 и 4. Внутри каждой последующей фазы: `tc-ingester` до `tc-query-api` (можно запрашивать только то, что было принято).

### 0.3 Правила тестирования (v1 T1–T12, скорректированные)

| № | Правило |
|---|---|
| T1 | `tc-domain`: обычные JUnit 5 + AssertJ, `*Test`, без Spring, без контейнеров. Каждый другой модуль TCS: полноконтекстный `@SpringBootTest` через вариант `@TcIntegrationTest` модуля, с именем `*IT`. Без срезов. |
| T2 | PostgreSQL только через Testcontainers (`postgres:18.7`), схема из реального changelog. |
| T3 | Kafka только через Testcontainers (`apache/kafka:4.2.2`, `auto.create.topics.enable=false`); топики создаются `KafkaTopicsFixture`. v2 нужен **один** кластер (без внешнего кластера). |
| T4 | Внешний HTTP только через WireMock: OIDC issuer (discovery + JWKS). Заглушки Vault больше не нужны. |
| T5 | Без `@MockitoBean` / `@SpyBean`. Разрешены: `MutableClock`, свойства на класс. |
| T6 | Одна конфигурация контекста на модуль. |
| T7 | Контейнеры — singleton JVM. |
| T8 | Изоляция через уникальные данные (`TestIds`): каждый тест использует собственные trace id, span id и значения атрибутов. |
| T9 | Асинхронность ожидается с Awaitility, никогда через sleep. |
| T10 | Время только из bean `Clock`; партиции в тестах через production `PartitionRepository`. |
| T11 | Имена методов `given_when_then`, `@DisplayName` на естественном языке без идентификаторов тестов. |
| T12 | Проверки сборки ArchUnit: `tc-domain` без фреймворков; `ingest.*` никогда не использует `query.*` и наоборот; DDL только в changelog и функциях партиций. |
| T13 | **Тесты стартера** остаются как сейчас: обычные JUnit + `ApplicationContextRunner`, без брокера (недоступный bootstrap server или записывающий `KafkaTemplate`). Один контрактный тест «стартер → TCS» на Testcontainers выполняется в фазе 7. |

### 0.4 Критерий готовности (каждый шаг)

- [ ] Компилируется с `-Werror`; Spotless применён.
- [ ] `mvn verify` зелёный для модуля и нижележащих слоёв.
- [ ] Каждый идентификатор теста шага реализован и зелёный.
- [ ] Покрытие строк ≥ 85 %, ветвей ≥ 75 % для слоя; каждый код ошибки задействован.
- [ ] Javadoc самодостаточен (без ссылок на разделы проекта, ADR или пункты плана).
- [ ] Документы 03/04/05 обновлены при изменении контракта (с примечанием «Отклонение»).

---

## 1. Фаза 0 — Сброс к v2 и spike

### 1.1 Репозиторий

Reactor v1 сохраняется замороженным в собственном каталоге; v2 — новый reactor рядом, заполненный переносимыми частями v1.

```text
tracing-system/
├─ tcs-v1/   pom.xml + tc-* — the v1 reactor as left at slice 2d-2b (frozen, builds on its own)
├─ tcs-v2/   pom.xml + tc-* — the v2 reactor (this plan)
├─ otlp-kafka-export-tracing-starter/, opentelemetry-demo/   independent projects (unchanged until Phase S)
└─ agent/design-v1, agent/design-v2
```

- [x] **0-1** Незафиксированная работа v1 среза 2d-2b перемещена в `tcs-v1/` вместе с остальной v1, по-прежнему незафиксированная; фиксировать ли её как окончательное состояние v1 — решение пользователя. v2 на ней не строится.
- [x] **0-2** `tcs-v1/`: корневой `pom.xml` и все модули `tc-*` перемещены с `git mv` (история сохранена); `mvn -f tcs-v1/pom.xml package -DskipTests` собирается.
- [x] **0-3** `tcs-v2/pom.xml`: `ru.aasmc:trace-collector:0.1.0-SNAPSHOT`, модули `tc-domain`, `tc-schema-changelog`, `tc-test-infra`, `tc-persistence`, `tc-schema-migrator`, `tc-ingester`, `tc-query-api`. Не перенесены: `tc-enricher`, `tc-control-plane`, `tc-maintenance`, `tc-kafka-support`, а также версии ShedLock и RE2/J.
- [x] **0-4** `tc-domain`: пустой пакет плюс `DomainArchitectureTest`. Объекты-значения v1, повторно используемые v2 (`TraceId`, `SpanId`, `Hex`, `SpanKind`, `StatusCode`, `SpanStatus`, `SpanEvent`, `SpanLink`, `TraceFlags`, `EpochNanos`, `AttributeValue`, `Attributes`, `DomainViolationException`, `ViolationCode`), копируются из `tcs-v1` в фазе 1, по одному и вместе с их тестами, когда они нужны тесту v2. Это сохраняет порядок TDD и позволяет избежать переноса кода только для v1.
- [x] **0-5** `tc-schema-changelog`: пустой master changelog (`databaseChangeLog: []`); changelog v2 пишутся в фазе 2, сначала тесты.
- [x] **0-6** `tc-persistence`: пустой пакет; репозитории, их тестовое приложение и `@PersistenceIT` добавляются в фазе 2.
- [x] **0-7** `tc-test-infra` скопирован без внешнего кластера Kafka, `VaultStubs`, DLQ обогащения, параметров changelog v1 и ролей v1 (`iac-bootstrap.sql` сохраняет `tc_owner`, `tc_migrator`, `tc_ingester`, `tc_query`). `TestJwtIssuer` выпускает токены `tcs.read` вместо ролей v1. `TestPartitions` удалён; фаза 2 добавляет его снова поверх `PartitionRepository` (2b-3).
- [x] **0-8** `tc-schema-migrator`: приложение и production `application.yaml` без параметров v1; `SchemaMigratorApplicationIT` проверяет, что он запускает Liquibase как `tc_migrator`, действуя как `tc_owner`. `MigrationsIT` и `RolesAndGrantsIT` пишутся заново в фазе 2 против схемы v2.
- [x] **0-9** `tc-ingester`, `tc-query-api`: скелеты приложений (без `tc-kafka-support`, пока без Caffeine). `CLAUDE.md`, рабочий процесс CI и README указывают на `tcs-v2/` и `agent/design-v2`.

### 1.2 Spike: проверка оставшихся предположений

- [x] **0-10** `TraceRequestMarshaler` → `ExportTraceServiceRequest.parseFrom`.
- [x] **0-11** `opentelemetry-proto` и его `protobuf-java`.
- [x] **0-12** Массивы PgJDBC в `INSERT … SELECT FROM unnest(…)`; пакеты по 3 000 строк; обработка времени.
- [x] **0-13** Блокировки удаления и создания партиций; `lock_timeout` внутри функции `SECURITY DEFINER`.
- [x] **0-14** `UNIQUE … INCLUDE` на партиционированном родителе; `ON CONFLICT DO NOTHING` без цели.
- [x] **0-15** `#paramName` в `MethodBasedEvaluationContext`; аннотации, объявленные в интерфейсе.
- [x] **0-16** (добавлено) `ANALYZE` партиционированных таблиц как `tc_ingester`.

Результаты и отклонения приведены в §10.1. Spike был одноразовым Maven-проектом вне репозитория (PostgreSQL 18.7 через Testcontainers).

### 1.3 Gate фазы 0

- [x] `mvn verify` зелёный в `tcs-v2` (`DomainArchitectureTest`, IT `tc-test-infra`, `SchemaMigratorApplicationIT`).
- [x] Результаты spike записаны в §10.1; отклонения внесены в 01, 03, 04 (и 06, 07 там, где показаны изменённые шаги).

---

## 2. Фаза S — Стартер v2 (`otlp-kafka-export-tracing-starter`)

### 2.1 Шаг a — API

- [x] **Sa-1** `TraceAttribute` (`@Repeatable`, `searchable`), `TraceAttributes`, `SearchableAttributeKeys`, `OtlpTraceRequestEncoder`, изменённый конструктор `KafkaSpanExporter`, новое свойство `tracing.searchable-attribute-keys` (03 §2).
- [x] **Sa-2** Версия `0.1.0-SNAPSHOT`; зависимости по 03 §2.3. Стартер является модулем `tcs-v2/otlp-kafka-export-tracing-starter` (§10.2).

### 2.2 Шаг b — Тестовая модель

- [x] **Sb-1** `SpanDataFixtures`: спаны с каждым типом атрибута, событиями, связями, двумя resource, двумя scope, статусом ошибки (построены с `TestSpanData` из `opentelemetry-sdk-testing`).
- [x] **Sb-2** `RecordingKafkaTemplate` (подкласс `KafkaTemplate` поверх `MockProducer`) для захвата записей без брокера.
- [x] **Sb-3** `IdpServiceFixture`: bean с `@TraceAttribute(s)` на классах и интерфейсах, повторяющие UC-12.

### 2.3 Шаг c — Тесты (red)

| Id | Тестовый класс | Поведение |
|---|---|---|
| S-01 | `OtlpTraceRequestEncoderTests` | Декодированный запрос равен входу: идентификаторы, время, kind, status, атрибуты каждого типа, события, связи, dropped counts |
| S-02 | `OtlpTraceRequestEncoderTests` | Два resource → два `ResourceSpans`; два scope → два `ScopeSpans` |
| S-03 | `KafkaSpanExporterTests` | Одна запись на трейс; ключ = trace id из 32 шестнадцатеричных символов в нижнем регистре; значение декодируется |
| S-04 | `KafkaSpanExporterTests` | Один заголовок `tcs-searchable-attribute` на присутствующий searchable-ключ; ни одного для остальных; заголовка нет, когда ничего не присутствует |
| S-05 | `KafkaSpanExporterTests` | Сбой отправки и частичный сбой приводят к сбою результата с одним предупреждением на пакет; shutdown сбрасывает и закрывает производителя один раз и отклоняет более поздние экспорты |
| S-06 | `SearchableAttributeKeysTests` | Начальные ключи; добавленные ключи; параллельные добавления |
| S-07 | `TraceAttributeInterceptorTests` | Одиночная `@TraceAttribute` на возвращаемом значении (существующее поведение) |
| S-08 | `TraceAttributeInterceptorTests` | Контейнер `@TraceAttributes` и повторяющаяся форма дают одинаковые атрибуты |
| S-09 | `TraceAttributeInterceptorTests` | Аргументы по имени, `#p0`, `#a0`, `#args`, `#result`; повторные вызовы с разными аргументами и результатами каждый получают собственные значения (кэшируются только разобранные выражения) |
| S-10 | `TraceAttributeInterceptorTests` | Результат `void` / `null`: выражения аргументов применяются, выражения результата пропускаются без WARN |
| S-11 | `TraceAttributeInterceptorTests` | Типизированные значения: string, enum, boolean, int/long, float/double, другие объекты |
| S-12 | `TraceAttributeInterceptorTests` | Ошибка вычисления записывается в лог, не выбрасывается; неразбираемое выражение записывается один раз и пропускается; остальные атрибуты всё равно устанавливаются; результат метода возвращается |
| S-13 | `TraceAttributeInterceptorTests` | Метод выбрасывает исключение: атрибутов нет, исключение без изменений |
| S-14 | `TraceAttributeInterceptorTests` | `searchable = false` устанавливает атрибут, но не регистрирует ключ |
| S-15 | `TraceAttributeInterceptorTests` | Аннотация, объявленная на методе интерфейса, применяется с JDK- и CGLIB-прокси, в контексте Boot с AspectJ и без него в classpath |
| S-16 | `OtlpKafkaTracingAutoConfigurationTests` | Экспортёр и advisor зарегистрированы; значения производителя по умолчанию, включая `max.block.ms`; поля baggage tag и настроенные ключи являются searchable; отключённый экспорт сохраняет advisor; пользовательские bean имеют приоритет; с автоконфигурацией tracing Boot batch span processor Boot передаёт спаны экспортёру |
| S-17 | `OtlpKafkaTracingEnvironmentListenerTests` | OTLP-экспорт Boot выключен, а sampling копируется во время экспорта; явные свойства побеждают; ничего при отключении; добавляется один раз |

### 2.4 Шаги d, e

- [x] **Sd-1** Реализовать; `TraceMessage`, `TraceMessageMapper` и их тесты не переносятся.
- [x] **Sd-2** `mvn install`; обновить `opentelemetry-demo` до `0.1.0-SNAPSHOT` и добавить демонстрационные эндпоинты IdP (03 §2.10); `./mvnw test` зелёный.
- [x] **Se-1** Gate: S-01…S-17 зелёные; README стартера описывает контракт передачи и формы аннотаций; раздел стартера `CLAUDE.md` обновлён.

---

## 3. Фаза 1 — Домен (`tc-domain`)

### 3.1 Шаг a — API

- [x] **1a-1** Типы 05 §3–§4 с контрактами Javadoc: `TraceId`, `SpanId`, `EpochNanos`, `AttributeValue`, `Attributes`, `Span`, `Resource`, `ResourceHash`, `InstrumentationScope`, `SearchableKeys`, `IndexedValues`, `RetentionWindow`, `TraceSummary`, `BusinessOperationDefinition`, `KeyValue`, `Correlation`, `WalkStart`, `WalkLimits`, `CorrelationLookup`, `OperationLinker`, `BusinessOperation`, значения `ViolationCode`.

### 3.2 Шаг b — Тестовая модель (`tc-domain` test-jar, `…testmodel.domain`)

- [x] **1b-1** `SpanBuilder`, `AttributesBuilder` (адаптированы из v1), `TestTime`.
- [x] **1b-2** `IdpScenario`: T1, T2, T3 со значениями 06 §4, плюс порядки (T3 перед T2, T1 истёк).
- [x] **1b-3** `InMemoryCorrelationLookup`: фиктивный порт поверх списка `Correlation`, с возможностью возвращать строки в перемешанном порядке и подсчитывать вызовы.

### 3.3 Шаг c — Тесты (red)

| Id | Тестовый класс | Поведение |
|---|---|---|
| D-01 | `TraceIdTest`, `SpanIdTest` | Round-trip bytes/hex; длина, регистр, отклонение полностью нулевых; отображение UUID |
| D-02 | `SpanTest` | `end < start` отклоняется; длительность; обнаружение root |
| D-03 | `IndexedValuesTest` | Канонические формы каждого типа; массивы выравниваются на один уровень; kvlist/bytes пропускаются; слишком длинные значения отбрасываются |
| D-04 | `SearchableKeysTest` | Объединение объявленных и настроенных ключей; пустые входы |
| D-05 | `RetentionWindowTest` | Граница истечения выровнена по сетке ширины; граница drop; cover-until; допуск будущего |
| D-06 | `RetentionWindowTest` | Свойство: для многих значений `now` и ширин каждая удаляемая партиция заканчивается на границе истечения или раньше |
| D-07 | `RetentionWindowTest` | Недопустимые конфигурации отклоняются (неположительные длительности, tolerance ≥ ahead, window < width) |
| D-08 | `ResourceHashTest` | Детерминированность; schema URL меняет хеш; равные байты дают равный хеш |
| D-09 | `ResourceTest` | `serviceName` из атрибутов, по умолчанию `unknown_service` |
| D-10 | `TraceSummaryTest` | Root = самый ранний спан без родителя; запасной вариант частичного трейса; количества, сервисы, start/end; независимость от порядка (перестановки) |
| D-11 | `BusinessOperationDefinitionTest` | Валидация имени/ключей; первичный ключ |
| D-12 | `OperationLinkerTest` | IdP из `as-777`, из кода, из T1, из T3 → {T1, T2, T3} |
| D-13 | `OperationLinkerTest` | Результат не зависит от порядка строк lookup и того, какие трейсы уже существуют (T3 без T2 → {T3} из кода) |
| D-14 | `OperationLinkerTest` | Следуют только ключи определения; два определения с общим ключом не смешиваются |
| D-15 | `OperationLinkerTest` | Циклы завершаются; значение hub усекается на `maxTraces`; усечение `maxRounds` |
| D-16 | `OperationLinkerTest` | Чужой ключ в `FromValue` отклоняется; трейс без значений → пустая операция |
| D-17 | `OperationLinkerTest` | Каждый раунд запрашивает только новые значения и новые трейсы (подсчёт вызовов) |
| D-18 | `DomainArchitectureTest` | Сохранён: зависимости от фреймворков отсутствуют |

### 3.4 Шаги d, e

- [x] **1d-1** Реализовать.
- [x] **1e-1** Gate: D-01…D-18 зелёные; 05 соответствует коду.

---

## 4. Фаза 2 — Данные

### 4.1 Шаг a — API

- [x] **2a-1** Changelog `001-data-tables.sql`, `002-partition-functions.sql`, `900-grants.sql` (04 §4) — пишутся после того, как их тесты станут red.
- [x] **2a-2** Интерфейсы репозиториев в `tc-persistence`: `SpanBatchWriter` (`write(IngestBatch)`), `PartitionRepository` (`tryLock`, `ensure`, `dropEndingBefore`, `deleteResourcesLastSeenBefore`, `analyzeTables`, `coveredUntil`), `TraceReader` (`spans`, `resources`, `tracesContainingSpan`), `AttributeSearchRepository` (`matchingTraces`), `TraceSummaryRepository` (`summaries`), `AttributeKeyRepository` (`keysSeen`), `TraceAttributeLinks implements CorrelationLookup`.
- [x] **2a-3** Record строк: `ResourceRow`, `SpanRow`, `AttributeRow`, `IngestBatch`.

### 4.2 Шаг b — Тестовая модель (`tc-persistence` test-jar, `…testmodel.db`)

- [x] **2b-1** `IngestBatchBuilder` для тестов (строки из доменных `Span` с выбранным `received_at`).
- [x] **2b-2** Дополнения `JdbcProbe`: `spanCount(traceId)`, `attributeRows(traceId)`, `partitions(parent)`, `resource(hash)`, `explain(sql, params)`.
- [x] **2b-3** `TestPartitions`, делегирующий `PartitionRepository.ensure`.

### 4.3 Шаг c — Тесты (red)

| Id | Тестовый класс | Поведение |
|---|---|---|
| P-01 | `MigrationsIT` | Changelog применяется к пустой схеме; повторный запуск — no-op; grants повторно применяются при изменении |
| P-02 | `RolesAndGrantsIT` | `tc_ingester` может вставлять данные и выполнять четыре функции, не может выбирать спаны, удалять таблицы или удалять resource напрямую; `tc_query` может только выбирать; `PUBLIC` ничего не выполняет |
| P-03 | `PartitionRepositoryIT` | `ensure` создаёт выровненные партиции для обоих родителей до границы, идемпотентен, продолжает после изменения ширины без перекрытия, записывает строки `data_partition`; завершается, пока другая транзакция читает родителя или удерживает открытую вставку; воссоздаёт партицию, чья таблица была удалена вручную, и заполняет разрыв без перекрытия соседей |
| P-04 | `PartitionRepositoryIT` | `dropEndingBefore` удаляет ровно партиции, заканчивающиеся на границе или раньше; возвращает количество; соблюдает lock timeout (параллельная открытая транзакция, удерживающая блокировку родителя → `55P03` в пределах тайм-аута) |
| P-05 | `PartitionRepositoryIT` | Advisory lock: два параллельных `tryLock` в двух транзакциях → ровно один true |
| P-06 | `PartitionRepositoryIT` | `deleteResourcesLastSeenBefore` удаляет только более старые resource; `analyzeTables` как `tc_ingester` оставляет статистику для родителей и каждой партиции |
| P-07 | `SpanBatchWriterIT` | Записывает resource, спаны, строки атрибутов; значения совершают round-trip (идентификаторы, время, JSON с каждым типом атрибута) |
| P-08 | `SpanBatchWriterIT` | Один пакет дважды → новых строк нет; `last_seen_at` resource никогда не движется назад |
| P-09 | `SpanBatchWriterIT` | Строка без партиции → `23514` предоставляется как типизированное исключение |
| P-10 | `SpanBatchWriterIT` | Часовой пояс сессии UTC независимо от зоны JVM (запуск на не-UTC JVM) |
| P-11 | `TraceReaderIT` | Трейс по id через несколько партиций, упорядоченный; предел; resource по хешу |
| P-12 | `TraceReaderIT` | Спан по id; несколько трейсов с одним span id |
| P-13 | `AttributeSearchRepositoryIT` | AND критериев по разным спанам трейса; временной диапазон; страницы cursor без разрывов и дубликатов |
| P-14 | `AttributeSearchRepositoryIT` | `EXPLAIN` использует `trace_attribute_uk` и отсекает партиции ниже `received_from` |
| P-15 | `TraceSummaryRepositoryIT` | Сводки SQL равны `TraceSummary.of` для тех же спанов (включая частичные трейсы) |
| P-16 | `AttributeKeyRepositoryIT` | Distinct-ключи через skip scan |
| P-17 | `TraceAttributeLinksIT` | `tracesWith` и `valuesOf` возвращают строки IdP; `OperationLinker` поверх реального порта даёт {T1, T2, T3} |
| P-18 | `EncodingsIT` | `TraceId` ↔ `uuid`, `SpanId` ↔ знаковый `bigint`, числовые формы JSON (`3` против `3.0`, границы int64) сохраняются в jsonb |

### 4.4 Шаги d, e

- [x] **2d-1** Changelog и grants (P-01, P-02).
- [x] **2d-2** Функции партиций и репозиторий (P-03…P-06).
- [x] **2d-3** Writer (P-07…P-10).
- [x] **2d-4** Reader и связи (P-11…P-18).
- [x] **2e-1** Gate: P-01…P-18 зелёные; 04 соответствует коду; `tc-schema-migrator` создаёт первые партиции после миграции (расширение P-01).

---

## 5. Фаза 3 — Приложение

### 5.1 Шаг a — API

- [x] **3a-1** `tc-ingester`: `OtlpRecordDecoder`, `IngestBatchBuilder`, `ResourceWriteCache`, `IngestService`, `DeadLetterPublisher` (уровень интерфейса), `IngesterProperties`.
- [x] **3a-2** `tc-query-api`: `TraceAssembler`, `AttributeSearch` (+ `SearchCriteria`, `Cursor`), `BusinessOperationService`, `BusinessOperationProperties`, `QueryProperties`.

### 5.2 Шаг b — Тестовая модель

- [x] **3b-1** `OtlpRecords`: строит записи Kafka (`ConsumerRecord<String, byte[]>`) из вывода реального кодировщика стартера (фаза S), с заголовками и временными метками; эталонные файлы для одной записи IdP на сервис, перегенерируемые при изменении версии стартера (diff приводит к сбою сборки).
- [x] **3b-2** Фабрика недопустимых записей: мусорные байты, JSON v1, 15-байтовый trace id, нулевой span id, `end < start`.

### 5.3 Шаг c — Тесты (red)

| Id | Тестовый класс | Поведение |
|---|---|---|
| A-01 | `OtlpRecordDecoderIT` | Эталонные записи декодируются; недопустимые записи отклоняются с правильной причиной; пустой запрос принимается |
| A-02 | `IngestBatchBuilderIT` | Индексируются только заголовки ∪ настроенные ключи; пределы длины значения и на спан; хеш resource и имя сервиса; дедупликация в пакете |
| A-03 | `IngestServiceIT` | Пакет записей IdP → строки; истёкшие записи пропускаются и учитываются; будущие записи в DLQ |
| A-04 | `IngestServiceIT` | Poison-запись → DLQ с заголовками, остальное записано |
| A-05 | `IngestServiceIT` | DLQ недоступен → весь пакет завершается сбоем (ничего не записано) |
| A-06 | `ResourceWriteCacheIT` | Обновление по времени записи; запись сохраняется только после commit (rollback → перезаписывается в следующий раз) |
| A-07 | `PartitionMaintainerIT` | Один запуск создаёт и удаляет по `MutableClock`; работает только один из двух параллельных запусков; lock timeout оставляет состояние без изменений |
| A-08 | `TraceAssemblerIT` | `TraceView` для T2, включая resource, типизированные атрибуты, события, связи; не найдено; усечение |
| A-09 | `AttributeSearchIT` | Разбор критериев, ограничение с предупреждением, round-trip cursor, пределы, `NO_CRITERIA` / `TOO_MANY_CRITERIA` |
| A-10 | `BusinessOperationServiceIT` | Операция IdP из значения и из трейса; операции трейса по нескольким определениям; флаги усечения; неизвестное определение / чужой ключ |
| A-11 | `BusinessOperationPropertiesIT` | Недопустимые определения приводят к сбою запуска контекста (дублирующиеся имена, пустые ключи, дублирующиеся ключи) |
| A-12 | `QueryTimeoutIT` | Запрос, превышающий `statement-timeout`, отображается на `QueryTimeoutException` |

### 5.4 Шаги d, e

- [x] **3d-1** Сервисы инжестора (A-01…A-07). **3d-2** Сервисы запросов (A-08…A-12).
- [x] **3e-1** Gate.

---

## 6. Фаза 4 — Обмен сообщениями и планирование

### 6.1 Шаги a, b

- [x] **4a-1** `IngesterKafkaConfiguration` (пакетный контейнер, `AckMode.BATCH`, `DefaultErrorHandler` с экспоненциальной задержкой), `OtlpRecordListener`, планировщик для `PartitionMaintainer`, порядок запуска (maintainer до контейнера).
- [x] **4b-1** Помощники `KafkaProbe` для производства эталонных записей с заголовками и чтения зафиксированных смещений; `KafkaTopicsFixture` создаёт `otlp-traces` и `otlp-traces.dlq`.

### 6.2 Шаг c — Тесты (red)

| Id | Тестовый класс | Поведение |
|---|---|---|
| M-01 | `OtlpRecordListenerIT` | Записи, произведённые в `otlp-traces`, становятся строками; смещения фиксируются после появления строк |
| M-02 | `OtlpRecordListenerIT` | Poison-запись попадает в DLQ; потребление продолжается |
| M-03 | `ReplayIT` | Сброс группы в начало → новых строк нет |
| M-04 | `PostgresOutageIT` | База данных недоступна (контейнер приостановлен) → смещения не фиксируются, lag растёт; возобновление → строки записаны один раз |
| M-05 | `MissingPartitionIT` | Партиции удалены вручную → слушатель воссоздаёт их, и пакет успешен |
| M-06 | `StartupIT` | Новая схема без партиций → maintainer выполняется до первого poll |
| M-07 | `SchedulerIT` | Продвижение часов на одну ширину запускает create/drop при следующем запуске |
| M-08 | `SelfTracingIT` | Инжестор не экспортирует спаны (`otlp-traces` ничего не получает от самого TCS) |

### 6.3 Шаги d, e

- [x] **4d-1** Реализовать. **4e-1** Gate, включая 10 запусков M-тестов в CI без нестабильности.

---

## 7. Фаза 5 — REST API (`tc-query-api`)

- [x] **5a-1** Документ OpenAPI (`/api/v2`), DTO (03 §4.4), каталог ProblemDetail (03 §4.11), безопасность (scope `tcs.read`).
- [x] **5b-1** Токены `TestJwtIssuer` с `tcs.read` и без; начальные данные IdP через writer фазы 2.

| Id | Тестовый класс | Поведение |
|---|---|---|
| R-01 | `TraceControllerIT` | `GET /traces/{id}` 200 / 400 / 404; форма JSON соответствует 06 UC-05 |
| R-02 | `SpanControllerIT` | `GET /spans/{id}` 0, 1, n совпадений |
| R-03 | `SearchControllerIT` | Разбор `attr.*` (ключи с точками), пагинация через `nextCursor`, заголовок `Warning` при ограничении, ошибки |
| R-04 | `AttributeKeysControllerIT` | Список ключей; TTL кэша с `MutableClock` |
| R-05 | `BusinessOperationControllerIT` | Список определений с `seenInWindow`; операция по значению; операции трейса; коды 400/404 |
| R-06 | `SecurityIT` | 401 без токена, 403 без scope, health общедоступен, CORS |
| R-07 | `ProblemDetailIT` | Каждый код ошибки 03 §4.11 имеет тестовый путь, включая `503 QUERY_TIMEOUT` |
| R-08 | `OpenApiIT` | `/v3/api-docs` соответствует сохранённому документу (diff приводит к сбою) |
| R-09 | `ReplicaFallbackIT` | Datasource реплики недоступен → используется primary |

- [x] **5d-1** Реализовать. **5e-1** Gate.

---

## 8. Фаза 6 — UI (`tc-ui`)

- [x] **6a-1** Маршруты и компоненты (03 §6); API-клиент сгенерирован из сохранённого документа OpenAPI.
- [x] **6b-1** Обработчики Mock Service Worker, обслуживающие JSON-фикстуры R-тестов.
- [x] **6c-1** Тесты (Vitest + Testing Library; Playwright для сценариев), сначала red:

| Id | Поведение |
|---|---|
| U-01 | Поле поиска направляет 32-hex к трейсу, 16-hex к поиску спана, отклоняет другой ввод |
| U-02 | Форма критериев атрибутов с автодополнением ключа; таблица результатов с «Load more» |
| U-03 | Waterfall: глубина из parent id, баннер частичного трейса, выделение спана из `?span=` |
| U-04 | Drawer сведений о спане: типизированные атрибуты, события, связи, resource |
| U-05 | Chips бизнес-операций на странице трейса; страница временной шкалы со связывающими значениями и баннером усечения |
| U-06 | Вход OIDC, незаметное обновление, страница 403, сообщение 503 |

- [x] **6d-1** Реализовать. **6e-1** Gate: доступность Lighthouse ≥ 90; bundle < 300 КБ gzip.

---

## 9. Фаза 7 — E2E, производительность, развёртывание

### 7-0. Полная живая демонстрация Docker Compose и README

- [x] **7-0a Контракты API/развёртывания:** разделить существующий независимый `opentelemetry-demo` ровно на три исполняемых бизнес-модуля — `idp-service` (общедоступный трёхшаговый вход), `account-service` (учётные данные/OTP), `audit-service` (события безопасности/аудит токенов). Использовать реальный стартер v2 в каждом. T1 first-factor → account → audit, T2 second-factor → account → audit, T3 token exchange → audit; нижестоящие вызовы RestClient распространяют контекст W3C. Повторно использовать ключи `idp.login` `idp.auth_session_id` (T1/T2) и SHA-256 `oauth.authorization_code` (T2/T3); добавить searchable `user_id`, `client_id`, `auth.factor` и неиндексируемый `otp.attempt`. Никогда не трассировать/логировать исходные пароли, OTP, коды или токены.
- [x] **7-0b Тестовая модель:** детерминированные синтетические пользователи/workflow builder, захват спанов в памяти, фикстуры WireMock нижестоящего `traceparent`/timeout, детерминированный транспорт генератора нагрузки, помощники Compose/live API/Keycloak. Преобразовать существующие демонстрационные тесты к внедрению через конструктор и русским комментариям/DisplayName.
- [x] **7-0c Тесты сначала red:** L-01…L-12 ниже; записать причины red. Тесты MockMvc/jsdom/MSW не заменяют живое доказательство Compose.
- [x] **7-0d Реализация:** параметризованные Dockerfile JVM (включая starter + parent POM), корневой `docker-compose.yml`, `.env.example`, начальная загрузка ролей PostgreSQL, инициализация топиков Kafka, realm/пользователи Keycloak, непрерывный генератор бизнес-нагрузки и живой verifier. Публиковать только loopback UI `8080`, query API `8081`, IdP `8082`, Keycloak `9080`; без портов database/Kafka/account/audit. Порядок с health-гейтами: PostgreSQL → migrator завершается 0; Kafka → topics завершается 0; Keycloak → users завершается 0; затем ingester/query/UI/demo/load. Concurrency инжестора демо 3, ограниченные ресурсы JVM/контейнера, роли наименьших привилегий и без монтирования сокета Docker.
- [x] **7-0e Ревью/приёмка:** независимое холодное ревью, исправления/повторное ревью, специалист по приёмке, три последовательных чистых живых smoke-запуска, полные сборки TCS/demo/UI, обновления плана/состояния/KB и отдельные коммиты. Вложенный git-репозиторий `opentelemetry-demo` зафиксирован на совместимом SHA, записанном корневым проектом.

| Id | Требуемое доказательство |
|---|---|
| L-01 | Полный трёхшаговый поток idp-service, сбои, хешированный код и типизированные атрибуты аннотаций |
| L-02 | Поведение пароля/OTP account-service и аннотации |
| L-03 | События audit-service, аннотации и ограниченное состояние |
| L-04 | Каждый бизнес-сервис обнаруживает реальный KafkaSpanExporter с правильным service.name |
| L-05 | WireMock доказывает распространение распределённого traceparent; отображение timeout/ошибок работает |
| L-06 | Генератор выполняет полные workflow с ограниченной параллельностью/повторами, детерминированным seed, смесью сценариев, jitter и graceful/finite shutdown |
| L-07 | Статический контракт Compose: ровно три бизнес-сервиса, health/зависимости, нет ненужных опубликованных портов или зафиксированных секретов |
| L-08 | Живой поиск `idp.login` возвращает ровно три трейса с ожидаемыми сервисами/атрибутами |
| L-09 | Реальный сценарий Playwright через Keycloak и реальный UI: вход, поиск, три полосы временной шкалы, трейсы/drawer, searchable против неиндексируемых атрибутов |
| L-10 | Уникальная poison-запись достигает реального DLQ с UNDECODABLE/source-заголовками/исходными байтами; приём продолжается, и метрика dead_letter увеличивается |
| L-11 | Пауза PostgreSQL создаёт lag/отсутствие новой видимой операции; trap всегда снимает паузу; восстановление предоставляет ровно три трейса без дублирующихся идентичностей спанов |
| L-12 | Пути JWT/CORS 200/401/403, проверка секретов в логах/атрибутах, пятиминутная конечная нагрузка/без OOM/без перезапусков/ограниченный lag; не утверждение о бенчмарке профиля M |

**Профиль нагрузки:** по умолчанию одна бизнес-операция/с, два worker, 50 синтетических пользователей, jitter и ограниченная незавершённая работа; 80 % успешных входов, 10 % ограниченного workflow недопустимого OTP, 5 % workflow исправленного неправильного пароля, 5 % истёкшего/недопустимого шага workflow. `LOAD_RATE`, `LOAD_WORKERS`, `LOAD_USERS`, `LOAD_DURATION`, `LOAD_SEED`; бизнес-ошибки 4xx не повторяются вслепую, неоднозначные одноразовые шаги безопасно прекращают workflow.

**Результат README:** корневой `README.md` плюс руководство демо: архитектура/граф вызовов, предварительные требования/ресурсы/порты, настройка `.env`, холодный запуск/проверки health/migrator, вход Keycloak demo/noaccess, управляемый сценарий операции UI, управление генератором/логи/конечные запуски, примеры токенов API, команды smoke/Playwright/DLQ/сбоя, сборки разработки (starter + parent), диагностика database/Kafka/DLQ, ограничения безопасности/только демо, поведение retention/перезапуска и `down` против `down -v`. `03-low-level-design.md` и `CLAUDE.md` обновлены до фактических команд трёх модулей. Приёмка начинается с чистого `down -v --remove-orphans` и не отмечает фазу 6 принятой преждевременно.

- [x] **7-1** `IdpLoginE2EIT` (Testcontainers Kafka + PostgreSQL, демонстрационное приложение с реальным стартером, инжестором и query API): три демонстрационных запроса → `GET /business-operations/idp.login?key=idp.auth_session_id&value=…` возвращает три трейса. Охватывает контракт «стартер → TCS» (T13).
- [x] **7-2** `CollectorCompatibilityE2EIT`: контейнер OTel Collector с `kafkareceiver` (`topics: [otlp-traces]`, `encoding: otlp_proto`) и экспортёром `debug` читает записи стартера без ошибок (проверяет 01 §3.2).
- [x] **7-3** Проверка retention: запустить с окном 5 мин и шириной партиции 1 мин; данные исчезают по расписанию; ошибок вставки на границе нет.
- [ ] **7-4 — отложено по указанию пользователя (2026-12-04).** Проверка переключения при сбое (B7 из 04 §10). Failover и production setup не входят в текущий объём.
- [ ] **7-5 — отложено по указанию пользователя (2026-12-04).** Бенчмарк B1…B6 при профиле M; заменить предположения в 02 §10 и 04 §9 измерениями.
- [ ] **7-6 — отложено по указанию пользователя (2026-12-04).** Helm chart: ingester, query API, UI, migrator job; запросы на создание топиков для платформенной команды (02 §7); дашборд и оповещения Grafana (02 §11.5); runbook (обработка DLQ, повторное воспроизведение, оповещения партиций). Production deployment не входит в текущий объём.

---

## 10. Результаты

### 10.1 Фаза 0 (2026-11-28)

**Структура как реализовано.** См. §1.1. `tcs-v2` собирается с `mvn verify` примерно за 25 с: `DomainArchitectureTest`; `TcContainersIT`, `KafkaContainersIT`, `WireMockIT`, `MutableClockIT` в `tc-test-infra`; `SchemaMigratorApplicationIT`.

**Результаты spike.**

| Элемент | Результат |
|---|---|
| 0-10 | **Подтверждено.** `TraceRequestMarshaler.create(spans)` + `writeBinaryTo` (OpenTelemetry 1.62.0) производят байты, которые `ExportTraceServiceRequest.parseFrom` (opentelemetry-proto 1.11.1-alpha) декодирует с равенством каждого поля: идентификаторы, trace state, kind, наносекундное время, код и сообщение статуса, атрибуты всех восьми типов (включая `Long.MAX_VALUE`, `NaN` в double-массиве), события, связи, имя/версию/атрибуты scope, schema URL resource. Те же байты разбираются как `TracesData`. `getBinarySerializedSize()` равен записанной длине. `create` **группирует по resource, затем по scope** (3 спана из 2 resource и 2 scope → 2 `ResourceSpans` с 2 и 1 `ScopeSpans`). Dropped counts равны total − recorded (`dropped_attributes_count = 2` для 8 записанных из 10). `Span.flags` равен `0x101` для sampled-спана с локальным родителем: младший байт содержит W3C flags, бит `0x100` означает «is-remote известен». Пустая полезная нагрузка разбирается как пустой запрос. |
| 0-11 | **Подтверждено, фиксация версии не нужна.** `opentelemetry-proto` 1.11.1-alpha зависит от `protobuf-java` 4.36.2, версией которого Spring Boot 4.1.3 управляет через `protobuf-bom`. В parent POM фиксируется только версия `opentelemetry-proto` (фаза 3). |
| 0-12 | **Подтверждено.** Массивы связываются через `NamedParameterJdbcTemplate` с `AbstractSqlTypeValue`, который вызывает `Connection.createArrayOf` (`timestamptz` с `OffsetDateTime`, `uuid`, `int8`, `int4`, `int2`, `text`; JSON как `text[]`, приводимый к `jsonb[]`); приведения `:x::type[]` разбираются правильно. Пакет из 3 000 спанов (21 столбец) занимает ≈ 29 мс против локального контейнера. jsonb точно сохраняет `9223372036854775807` и `3.0` как записано. **Отклонение:** связанная временная метка с наносекундами *округляется* до микросекунд (`.118456789` → `.118457`), поэтому инжестор явно усекает (04 §5.1). **Отклонение:** `options=-c TimeZone=UTC` в JDBC URL не действует, потому что PgJDBC отправляет зону JVM при начале соединения; работает `SET TIME ZONE 'UTC'` в `connection-init-sql` (04 §5.1). |
| 0-13 | **Подтверждено, с изменением.** `set_config('lock_timeout', …, true)` внутри функции `SECURITY DEFINER` применяется к её `DROP TABLE`: при читателе, удерживающем `ACCESS SHARE` на родителе, drop завершается сбоем `55P03` после тайм-аута (≈ 505 мс для 500 мс); открытая транзакция вставки блокирует его так же. Drop удерживает `ACCESS EXCLUSIVE` на **обоих** родителях до фиксации вызывающей транзакции, и тайм-аут остаётся установленным до этого момента. **Отклонение:** `CREATE TABLE … PARTITION OF` также берёт `ACCESS EXCLUSIVE` на родителя и истекал по времени рядом с читателем и рядом с открытой вставкой; `CREATE TABLE (LIKE …)` + `ATTACH PARTITION` не блокировался ни в одном случае. `tc.ensure_partitions` использует create + attach (04 §4.2, §7.5); maintainer фиксирует ensure, drop и cleanup отдельно (03 §3.10). |
| 0-14 | **Подтверждено.** `UNIQUE (…) INCLUDE (start_time)` на родителе создаёт соответствующий уникальный индекс на каждой партиции. `ON CONFLICT DO NOTHING` без цели пропускает существующие строки и дубликаты внутри того же оператора (2 идентичные строки атрибутов → 1 вставлена). Строки попадают в партицию своего `received_at`. Строка без партиции завершается сбоем SQLSTATE `23514` (`no partition of relation "span" found for row`), который Spring преобразует в `DataIntegrityViolationException`, как каждый `23xxx`. Поэтому слушатель проверяет SQLSTATE (03 §3.10). |
| 0-15 | **Частично опровергнуто.** `MethodBasedEvaluationContext` разрешает `#clientId`, `#p1`, `#a0` и добавленные `#args` и `#result` для JDK- и CGLIB-прокси (`-parameters` задаётся parent Boot). `findMergedRepeatableAnnotations` возвращает обе формы в порядке объявления. Но pointcut AspectJ `@annotation(TraceAttribute) \|\| @annotation(TraceAttributes)` **не сопоставляет** аннотацию, объявленную только на методе интерфейса (JDK и CGLIB). Advisor с `AnnotationMatchingPointcut(null, …, true)` (`checkInherited`) для обеих аннотаций сопоставляет все три случая. **Отклонение:** стартер регистрирует `TraceAttributeInterceptor` как `DefaultPointcutAdvisor` с инфраструктурной ролью вместо `@Aspect` (01 §5, 03 §2.6, §2.8). S-15 доказывает это внутри контекста Boot. |
| 0-16 | **Новое наблюдение.** Как `tc_ingester`, `ANALYZE tc.span, tc.trace_attribute` ничего не делает: PostgreSQL предупреждает `permission denied to analyze "span", skipping it`, и ошибка не достигает JDBC. `GRANT MAINTAIN` на родителях анализирует родителей, но пропускает каждую партицию с тем же предупреждением. Поскольку autovacuum, а с ним auto-analyze, выключен для партиций, они никогда не получили бы статистику. **Отклонение:** новая функция `SECURITY DEFINER` `tc.analyze_data_tables()` (04 §4.2), выполняемая `tc_ingester`; вызываемая как владелец, она заполняет статистику для родителей и партиций. |

**Прочие решения.**

- **Расположение стартера для фазы S** (согласовано): `tcs-v2/otlp-kafka-export-tracing-starter`, модуль reactor; см. §10.2.

### 10.2 Фаза S (2026-11-28)

**Как реализовано.**
- **Модуль.** `tcs-v2/otlp-kafka-export-tracing-starter` (`ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0-SNAPSHOT`) является модулем reactor v2. Он наследует parent POM reactor: `-Werror`, Spotless, JaCoCo и Boot 4.1.3 BOM. Он не зависит ни от одного модуля TCS. Стартер v1 в `otlp-kafka-export-tracing-starter/` не изменён и больше не используется.
- **Зависимости.**
  - Добавлена: `opentelemetry-exporter-otlp-common`. В test scope: `opentelemetry-sdk-testing`, `opentelemetry-proto` (версия зафиксирована в parent) и `aspectjweaver`, чтобы advisor тестировался с AspectJ и без него.
  - Удалены: `jackson-databind` и `aspectjweaver` со scope compile.
- **Классы.** `OtlpTraceRequestEncoder`, `KafkaSpanExporter`, `SearchableAttributeKeys`, `TraceAttribute`/`TraceAttributes`, `TraceAttributeInterceptor` с advisor bean, `OtlpKafkaTracingAutoConfiguration`. `OtlpKafkaTracingProperties` и `OtlpKafkaTracingEnvironmentListener` перенесены с новым свойством и Javadoc.
- **Тесты.** 37 тестов стартера (S-01…S-17). Тесты, написанные до кода, все сначала были red. Покрытие: строки 95,7 %, ветви 94,4 %.
- **Демо.** `opentelemetry-demo` использует 0.1.0-SNAPSHOT. `IdpLoginService` и `IdpLoginController` обслуживают `POST /demo/login/{first-factor,second-factor,token}` и хешируют authorization code. `IdpLoginTests` выполняет три запроса через полный контекст Boot и проверяет атрибуты на server-спане каждого запроса, используя in-memory span processor рядом с Kafka. Оба демонстрационных теста проходят.
- **Контракт передачи и формы аннотаций.** Задокументированы в `README.md` стартера.

**Отклонения.**
- **S-08** больше не утверждает порядок объявления: атрибуты спана — map, поэтому порядок не наблюдаем. Дублирующиеся ключи не являются поддерживаемым использованием.
- **S-17 новый.** У environment listener не было собственного тестового класса.
- **`RecordingKafkaTemplate`** — `KafkaTemplate` поверх `MockProducerFactory` spring-kafka с `MockProducer`, не завершающим автоматически. Тесты решают, когда отправки успешны или неудачны, а template подсчитывает flush.
- **Типы fixture общедоступны.** С `FilteredClassLoader` (случай без AspectJ) CGLIB не может наследовать package-private классы.
- **Потребителям нужен reactor POM.** Опубликованный POM называет `ru.aasmc:trace-collector` parent, поэтому он должен устанавливаться или развёртываться вместе со стартером (`mvn install -pl otlp-kafka-export-tracing-starter -am`).

**Дополнение по ревью (ревью фазы S субагентом, исправлено перед передачей).**
1. **Процессор Boot победил.** `OpenTelemetryTracingAutoConfiguration` Spring Boot регистрирует свой `BatchSpanProcessor` первым, поэтому процессор стартера никогда не существовал в реальном приложении, а свойства пакетирования стартера не действовали.
   - Стартер теперь регистрирует только экспортёр. Пакетирование использует `management.opentelemetry.tracing.export.*` Boot.
   - Новый случай S-16 выполняется с автоконфигурациями tracing Boot и показывает, что завершённый спан становится записью.
2. **Неразбираемые выражения.** SpEL-выражение, которое не удавалось разобрать, выбрасывалось вызывающей стороне после выполнения метода. Теперь оно записывается в лог один раз и пропускается (S-12).
3. **Недоступный брокер.** Отправка ждала до стандартного для Kafka `max.block.ms` 60 с на единственном потоке экспорта. Теперь значение по умолчанию 5 с и настраивается.
4. **Жизненный цикл производителя.** Фабрика производителя была bean `SmartLifecycle`, поэтому Spring останавливал её до последнего экспорта, и она пересоздавала производителей во время shutdown. Теперь экспортёр владеет производителем и закрывает его в `shutdown()`. В демонстрационном запуске против недоступного брокера создаётся один производитель, сбрасывается, затем закрывается.
5. **Логирование.** Один WARN на неудачный пакет с количеством и причиной; сведения по трейсам на DEBUG.
6. **Быстрый сбой.** Экспортёр кодирует пустой запрос при создании, а `LinkageError` во время экспорта приводит к сбою этого экспорта. В README указано требование согласования версий OpenTelemetry.
7. **Поиск реестра.** Перехватчик разрешает реестр ключей один раз (`SingletonSupplier`).
8. **Пространство имён свойств.** Spring Boot 4 объявляет устаревшим `management.otlp.tracing.*`, старый главный переключатель стартера, на уровне `error`. Свойства перемещены в `tcs.tracing.*` (03 §2.7), а собственное свойство sampling стартера заменено значением по умолчанию для Boot.
9. **Меньшие исправления.** Документы и комментарии, имена тестов без истории, демо возвращает 400 для неизвестной сессии или кода, демо на Boot 4.1.3.

### 10.3 Фаза 1 (2026-11-28)

**Как реализовано.**

- **Классы.** Все типы 05 §3–§4 в `ru.aasmc.tracing.collector.domain` (`trace`, `attribute`, `retention`, `operation`), плюс `DomainViolationException` и `ViolationCode`. Объекты-значения v1 копировались с их тестами по мере необходимости тестам v2 (0-4).
- **Тесты.** 145 тестов, D-01…D-18, обычные JUnit 5 + AssertJ; тестовая модель (`SpanBuilder`, `AttributesBuilder`, `TestTime`, `IdpScenario`, `InMemoryCorrelationLookup`, `Permutations`, `DomainIds`, `Violations`) находится в test-jar. Покрытие: строки 96,4 %, ветви 95,6 %.
- **Отклонения документации (внесены в 05 с примечанием «Отклонение (фаза 1)»).** Ключи — обычные `String` (без `AttributeKey`); flags спана — `int` OTLP (без `TraceFlags`); `AttributeCriterion` появляется с вариантом использования поиска в фазе 3; аргументы `null` выбрасывают `NullPointerException`, `DomainViolationException` зарезервировано для нарушенных правил; `KeyValueListValue` содержит `Attributes`; `ResourceHash` хеширует кодировку с префиксом длины; спан, являющийся собственным родителем, отклоняется; границы партиций отсчитываются от `GRID_ORIGIN`.

**Дополнение по ревью (ревью фазы 1 субагентом, исправлено перед передачей).**

1. **Ограничение `dropBoundary` сохранено, документация исправлена.** Код ограничивает границу drop границей истечения; рецензент предложил убрать ограничение и сохранить неограниченную формулу документации. Отклонено: ограничение защищает партицию, созданную с более ранней шириной, чей конец не обязан попадать на сетку текущей ширины, — без него такая партиция могла бы быть удалена, пока ещё принимает записи (тест «более ранняя ширина» падает). Вместо этого 05 §3.5, 03 §3.10, 04 §7.2, 06 (UC-04) и 07 (SD-04) теперь показывают ограниченную семантику (`drop boundary = min(now − window − grace, expiry boundary)` = 09:40 в проработанном примере, граница удаления resource 09:30).
2. **Свойство D-06 усилено.** Тест свойства также проверяет партиции каждой другой ширины в матрице: конец удаляемой партиции (точка сетки любой более ранней ширины не после `dropBoundary`) никогда не лежит после границы истечения.
3. **`EmptyValue` задокументирован.** 05 §3.3 перечисляет его, а §3.4 отображает на отсутствие индексированных форм; предел длины указан в кодовых точках Unicode.
4. **Инварианты `RetentionWindow`.** 05 §3.5 теперь перечисляет правило `partitionWidth` целых микросекунд.
5. **Псевдокод обхода.** Псевдокод `link` в 03 теперь сначала читает значения начального трейса и учитывает начальный трейс, только когда он содержит значения определения, соответствуя `OperationLinker` и D-16.
6. **Меньшие примечания к контракту в 05.** `WalkLimits.maxTraces < Integer.MAX_VALUE` (для обнаружения предела ищется ещё один трейс); `Resource.serviceName()` использует `unknown_service`, если `service.name` отсутствует, пуст или не является строкой.
7. **Конфигурация maintainer.** 03 §3.10 больше не вызывает `dropLockTimeout`/`resourceRefreshInterval` на `RetentionWindow`; примечание указывает, что они поступают из конфигурации `tcs.retention.*` maintainer.
8. **Проверки `Span` на null.** Все компоненты теперь проверяются `requireNonNull` в компактном конструкторе.
9. **`BytesValue.equals`.** Читает поле напрямую вместо клонирующего аксессора.

### 10.4 Фаза 2 (2026-12-02)

**Как реализовано.**

- **Changelog.** `001-data-tables.sql`, `002-partition-functions.sql`, `900-grants.sql` по 04 §4 (ensure create+attach, lock timeout `set_config`, `tc.analyze_data_tables()`, grant `UPDATE (last_seen_at)` на уровне столбца, grants `runOnChange`). Migrator создаёт первые партиции после миграции (настройки `tcs.retention.*`, `ApplicationRunner`, вызывающий `tc.ensure_partitions`).
- **Адаптеры.** `JdbcPartitionRepository`, `JdbcSpanBatchWriter` (один `INSERT … SELECT FROM unnest(…)` на таблицу, `ON CONFLICT DO NOTHING`, монотонный upsert `last_seen_at`, временные метки в массивах как явный текст UTC — PgJDBC представляет массивы `Timestamp` в зоне JVM, обнаружено P-10), `JdbcTraceReader`, `JdbcAttributeSearchRepository` (две перегрузки, keyset cursor), `JdbcTraceSummaryRepository` (04 §8.4 + беззнаковый tiebreak span-id), `JdbcAttributeKeyRepository` (рекурсивный skip scan), `JdbcTraceAttributeLinks` (упорядочен по id). Весь SQL через `NamedParameterJdbcTemplate` с именованными параметрами (правило пользователя; обеспечивается ArchUnit).
- **Тесты.** 30 IT (P-01…P-18) + 2 теста ArchUnit в tc-persistence, `MigrationsIT`/`RolesAndGrantsIT` в tc-schema-migrator; тестовая модель (`IngestBatchBuilder`, `OtlpJson`, `TestPartitions`) в test-jar tc-persistence, дополнения `JdbcProbe` в tc-test-infra. IT задействуют модель grant через `SET ROLE` (`tc_ingester` для записи, `tc_query` для чтения).
- **Покрытие.** tc-persistence строки 100 %, ветви 96,9 %, обеспечивается `jacoco:check` (0.85/0.75) при verify.
- **Отклонения документации (внесены в 04 с примечаниями «Отклонение (фаза 2)»).** §5.2: JSON link не имеет `flags`; пустое значение OTLP хранится как JSON `null`. §8.4 (+§8.1): tiebreak root `(span_id < 0), span_id` — беззнаковый порядок, соответствующий `SpanId.compareTo`. §4.2: контракт функций партиций на интервалы только в секундах.

**Дополнение по ревью (ревью субагентом + приёмка, исправлено перед передачей).**

1. **Знаковый/беззнаковый порядок span-id.** SQL `ORDER BY span_id` знаковый, `SpanId.compareTo` беззнаковый — выбор root и порядок спанов могли расходиться с `TraceSummary.of`. Исправлено `(span_id < 0), span_id` везде; новый tiebreak-тест P-15; 04 обновлён.
2. **Тесты выполнялись как superuser.** Модель grant никогда не проверялась сквозным тестом. IT теперь выполняются под `SET ROLE tc_ingester`/`tc_query` (`RoleSwitchingDataSource`).
3. **Незащищённый advisory lock.** `tryLock()` вне транзакции молча ничего не блокировал; теперь выбрасывает `IllegalStateException` (тест добавлен).
4. **P-14 фиксировал вручную скопированный запрос.** Теперь выполняет EXPLAIN собственного SQL репозитория (именованные параметры раскрыты в `$n`) с реальными binds под `force_generic_plan`, проверяя отсечение партиций во время выполнения и использование индекса, соответствующего уникальному ограничению.
5. **Исправление соглашения.** Параметр `Optional<SearchCursor>` заменён перегрузками; внедрение в поля удалено из тестов; `jacoco:check` подключён; `coveredUntil()` = min по max на родителя; дублирующиеся критерии дедуплицированы; фикстуры допускают повторную инициализацию при повторном использовании контейнеров.
6. **Правила языка/JDBC (пользователь).** Все комментарии/Javadoc на русском; `NamedParameterJdbcTemplate` только с именованными параметрами — оба добавлены в `agent/orchestration/CONVENTIONS.md` и CLAUDE.md, применены ко всему reactor.

**Отложено.** Правило T12 ArchUnit «DDL только в changelog и функциях партиций» (по сути выполняется; единственный DDL в Java находится в тестовой фикстуре). SQLSTATE 57014 (statement timeout) задействуется в фазе 5 (`QueryTimeoutIT`), у P0001 (неположительная ширина) нет вызывающей стороны.

### 10.5 Фаза 3 (2026-12-02)

**Как реализовано.**

- **tc-ingester.** `OtlpRecordDecoder` (разбор OTLP protobuf, отклонение всей записи с `RejectionReason`, усечение µs), `IngestBatchBuilder` (хеш resource по необработанным байтам, searchable-ключи = заголовки ∪ настроенные, пределы, дедупликация в пакете), `ResourceWriteCache` (устаревание по времени записи, сохранение after-commit через синхронизацию транзакции, вытеснение по окну retention), `IngestService` (`@Transactional` поток пакета: истёкшее skip+count, future/poison → DLQ до любой записи, сбой DLQ приводит к сбою пакета), `PartitionMaintainer` (`runOnce()`: ensure → drop → cleanup+analyze под advisory lock, каждый в собственной транзакции). `IngestResult` содержит количества `expired`/`deadLettered` для метрик фазы 4. Тестовая модель: эталонные записи, закодированные реальным `KafkaSpanExporter` стартера (сохранённые `golden/*.bin`, diff, приводящий к сбою сборки, через `IdpGoldenRecordsTest`), фабрика `InvalidRecords` (включая tombstone со значением/заголовком null), `RecordingDeadLetterPublisher`.
- **tc-query-api.** `TraceAssemblerImpl`, `AttributeSearchImpl` (разбор критериев с предупреждениями ограничения, непрозрачный base64url cursor, короткое замыкание пустой страницы для полностью истёкших диапазонов), `BusinessOperationServiceImpl` (доменный `OperationLinker` поверх `TraceAttributeLinks`), `QueryTransactions` (read-only tx с `statement_timeout` области транзакции через `set_config`, SQLSTATE 57014 → `QueryTimeoutException`), валидируемые `BusinessOperationProperties`/`QueryProperties`/`RetentionSettings`. IT выполняются под production-ролями (чтение от `tc_query`, фикстуры от `tc_ingester`) через `TestRoles`/`RoleSwitchingDataSource` (перемещено в tc-test-infra).
- **Общее.** `OtlpJson` повышен до main tc-persistence (кодировка JSON хранения, используемая как writer, так и инжестором).
- **Тесты.** 25 IT инжестора + 2 эталонных теста (A-01…A-07), 36 IT запросов (A-08…A-12 + тесты покрытия); 295 тестов в reactor, все зелёные. Гейты покрытия (`jacoco:check` 0.85/0.75) добавлены в оба модуля: инжестор 98,1 %/85,1 %, query-api 97,9 %/85,1 %.
- **Отклонения документации («Отклонение (фаза 3)»).** 03 §3.10: форма `runOnce()`, `recordOnCommit`, планирование/метрики отложены до фазы 4. 03 §4.4: тип атрибута `empty`; statement timeout на транзакцию; `tcs.retention.window` на стороне запроса; nullable start/end операции; полностью истёкший допустимый диапазон возвращает пустую страницу с предупреждением ограничения вместо 400.

**Дополнение по ревью (ревью субагентом + приёмка, исправлено перед передачей).**

1. **Пробел в обработке poison-записи (критический).** Значение записи null или значение заголовка null обходило путь отклонения и приводило к NPE, навсегда блокируя партицию потребителя (детерминированный сбой при каждом повторе, запись никогда не достигала бы DLQ). Оба случая теперь явно отклоняются/пропускаются и покрыты записями `InvalidRecords` и тестами A-01/A-04.
2. **Неограниченный кэш.** `ResourceWriteCache` никогда не вытеснял записи; записи старше окна retention теперь удаляются при commit (тест вытеснения добавлен после того, как при приёмке обнаружили расхождение между отчётом и результатом verify).
3. **Вводящая в заблуждение ошибка.** Допустимый диапазон полностью до окна retention возвращал `INVALID_TIME_RANGE`, описывая вход, который клиент никогда не отправлял; теперь пустая страница с предупреждением ограничения (примечание отклонения в 03 §4.4).
4. **Меньшие исправления.** Количества expired/deadLettered `IngestResult` (нужны метрикам фазы 4), явная ветвь `NO_TIMESTAMP`, отклонение, отображаемое по коду нарушения, валидация `Indexing`/`Retention`, одно вычисление хеша на группу resource, защита перегенерации `GoldenFiles` от побочных записей относительно CWD, A-04 проверяет сведения DLQ.
5. **Проверка соглашений (правила пользователя).** `requireNonNull` для nullable-возвратов `queryForObject`; текстовые блоки вместо конкатенации `+`; все `@DisplayName` на русском (переведён 251); помощник `Columns` в writer спанов для читаемости. Записано в `agent/orchestration/CONVENTIONS.md`.

**Принятые отклонения от буквы правил.** `IdpGoldenRecordsTest` — обычный JUnit-тест в tc-ingester (сравнение байтов в памяти не требует контекста; дух T13). `BusinessOperationPropertiesIT`/`QueryPropertiesIT` используют `ApplicationContextRunner`, потому что сбой запуска невозможно наблюдать из работающего контекста.

**Отложено до фазы 4.** Слушатель/контейнер Kafka, реальный `DeadLetterPublisher`, maintainer `@Scheduled` + порядок запуска, метрики из `IngestResult`, перемещение подключения `IngesterTestConfiguration` в main config, правило T12 ArchUnit разделения ingest/query (сейчас обеспечивается границами модулей).


### 10.6 Ревью фаз 0–3 (2026-12-03)

**Область.** Запрошенное пользователем ревью зафиксированных фаз 0–3, артефактов оркестрации и базы знаний. Фаза 4 не была начата.

**Функциональные исправления.**

1. Положительные тайм-ауты базы данных ниже разрешения PostgreSQL 1 мс отклоняются при связывании конфигурации вместо молчаливого отключения тайм-аута.
2. Интервалы партиций сохраняют микросекундную точность через Java/JDBC, а имена партиций включают шесть цифр микросекунд. Интеграционное покрытие включает ширины 500 мс и 1500 мкс, точные границы, идемпотентный повторный запуск и запуск migrator.
3. Пагинация поиска атрибутов использует неизменный порядок `trace_id DESC` и cursor только из trace-id. Регрессионный тест вставляет поздние спаны как в уже возвращённый, так и в ещё не возвращённый трейс и доказывает, что возвращённый трейс не дублируется. Проектные документы 03, 04, 06 и 07 фиксируют изменение контракта.
4. Вычисление SpEL, преобразование значения/`toString()` и регистрация searchable-ключа находятся внутри защищённого пути перехватчика; сбой трассировки не может сломать бизнес-метод или помешать последующим атрибутам.
5. Вложенные kvlist используют однозначную кодировку `{"$kvlist":{...}}`; bytes сохраняют `{"$bytes":...}`. Рекурсивное декодирование охватывает пользовательские ключи, похожие на метки, во вложенных map и массивах, сохраняя совместимость с непомеченными сохранёнными объектами.
6. `maxSpansPerTrace` и `maxPageSize` отклоняют `Integer.MAX_VALUE`, сохраняя `limit + 1` безопасным.

**Исправления соглашений и инфраструктуры.** `Optional` — только тип возвращаемого значения (nullable-родитель спана имеет аксессор `Optional parent()`); тесты и тестовая инфраструктура используют внедрение через конструктор, русские комментарии/Javadoc, текстовые блоки и `NamedParameterJdbcTemplate` с именованными параметрами. Nullable-скалярные результаты не распаковываются неявно. Агрегированные предупреждения экспорта Kafka сохраняют stack trace, а настроенные searchable-ключи защитно копируются. Fixture плана P-14 сохраняет `PREPARE + force_generic_plan + EXPLAIN ANALYZE EXECUTE` на одном соединении, потому что PostgreSQL отклоняет `EXPLAIN (ANALYZE, GENERIC_PLAN)`; её проверки плана не были ослаблены.

**Проверка.** Запущенные оркестратором `mvn spotless:apply && mvn verify` в `tcs-v2`: **BUILD SUCCESS**, все 9 модулей, 305 тестов, ноль failures/errors/skips, все гейты JaCoCo зелёные. Статические проверки не нашли необработанного JDBC, позиционного SQL, внедрения в поля, устаревшей модели cursor или потери точности интервалов вне fixture архитектурных правил. Однофайловая база знаний теперь имеет восемь автоматических циклических JavaScript/SVG-потоков только для видимого содержимого, приостановку при reduced-motion и скрытии/вне экрана, адаптивную навигацию и явные границы реализованного/запланированного. Проверки Chromium прошли при 1440 px и 390 px: autoplay и полный цикл, якоря, reduced motion, отсутствие ошибок консоли и горизонтального переполнения.

**База знаний.** `docs/knowledge-base/index.html` и `.agents/skills/tcs-knowledge-base/SKILL.md` поставлены в отдельном коммите, чей footer идентифицирует коммит ревью, который он отражает.


### 10.7 Фаза 4 (2026-12-03)

**Как реализовано.**

- **Обмен сообщениями.** `IngesterKafkaConfiguration` использует container-factory configurer Boot, пакетные слушатели, `AckMode.BATCH`, production concurrency 8 и неограниченные повторы `DefaultErrorHandler` с экспоненциальной задержкой. `OtlpRecordListener` фиксирует работу базы данных перед возвратом для подтверждения смещения; SQLSTATE 23514 запускает `PartitionMaintainer.ensureNow()` и повтор. `KafkaDeadLetterPublisher` синхронно публикует исходные key/value плюс заголовки причины, исключения, исходной партиции и исходного смещения.
- **Жизненный цикл/планирование.** `StartupPartitionMaintenance` выполняется в фазе 0 SmartLifecycle, до контейнеров слушателей более поздней фазы; сбой прерывает запуск. `PartitionMaintenanceScheduler` использует fixed и initial delay, равные интервалу обслуживания, потому что lifecycle владеет немедленным запуском. Production-подключение перемещено из тестовой конфигурации в `IngesterConfiguration`; production self-OTLP export отключён.
- **Метрики.** `IngestMetrics` реализует каждый ingest meter из 03 §3.11. Метрики имеют явную **семантику обработки at-least-once**: учитываются только успешно зафиксированные попытки доставки, неудачные транзакции ничего не учитывают, а намеренное повторное воспроизведение учитывает ещё одну попытку, хотя записи базы данных остаются идемпотентными. Слушатель записывает их после фиксации транзакционного прокси. `PartitionMaintainer` предоставляет живой неотрицательный gauge `tcs.partitions.ahead` и точные счётчики dropped по таблицам; `countEndingBefore` выполняется в той же заблокированной транзакции, что drop, а счётчики увеличиваются после commit.
- **Тестовая инфраструктура.** `KafkaProbe` производит записи с заголовками и читает/сбрасывает смещения; `KafkaTopicsFixture` создаёт стандартные топики. Datasource тестов инжестора по умолчанию назначает рабочим потокам без переопределения `tc_ingester`, поэтому асинхронные пути слушателя/планировщика задействуют production grants; независимые probes остаются superuser.

**Тесты и гейты.** M-01…M-08 — 14 реальных интеграционных тестов, охватывающих строки-до-смещений, реальный DLQ и продолжение, идемпотентность повторного воспроизведения и семантику метрик, сбой/восстановление PostgreSQL, восстановление отсутствующей партиции, доказанный наблюдателем порядок запуска и прерывание запуска при сбое, фактические scheduled create/drop с точными счётчиками и отсутствие self-tracing. Финальная серия gate: 10/10 последовательных запусков, в каждом из которых все 14 M-тестов зелёные. Полный `mvn verify` оркестратора и специалиста по приёмке: **BUILD SUCCESS**, все 9 модулей, **327 тестов**, ноль failures/errors/skips, все гейты JaCoCo зелёные (tc-ingester 97,4 % строк / 84,0 % ветвей).

**Дополнение по ревью.** Независимое ревью первоначально потребовало семи исправлений: concurrency 8, явная семантика метрик повторного воспроизведения, неотрицательный gauge, валидация длительности retry/DLQ, доказательство запуска, независимое от восстановления 23514, асинхронные production-роли и точные проверки счётчиков по таблицам/rollback. Повторное ревью потребовало переместить два обычных теста в полноконтекстные IT и использовать реальную фазу жизненного цикла Kafka. Всё исправлено; окончательный независимый вердикт **APPROVE**, вердикт приёмки **ACCEPT**. Отчёты: `agent/orchestration/reports/4-review.md`, `4-rereview.md`, `4-final-review.md`, `4-acceptance.md`, `4-flake-gate.md`.

**Документация.** 03 §3.4/§3.5/§3.10/§3.11 и 04 §6.5/§7.1/§7.5 отражают фактическое подключение, метрики post-commit, жизненный цикл, механику count-before-drop и микросекундные имена партиций. База знаний обновлена отдельно после приёмки.


### 10.8 Фаза 5 (2026-12-03)

**Как реализовано.**

- **REST.** Все семь эндпоинтов `/api/v2` повторно используют сервисы/представления фазы 3: трейс по id, поиск спана (новый прикладной API `SpanMatches`), поиск/ключи атрибутов, определения бизнес-операций, операция по значению и операции трейса. Ошибки RFC 9457 используют стабильный каталог `code`; недопустимые id путей — 400, отсутствующие ресурсы — 404, реальные тайм-ауты базы данных — 503. Поиск сохраняет каждое повторное значение `attr.*`, объединяет distinct-пары AND, дедуплицирует точные повторы и выдаёт заголовки Warning RFC 7234.
- **Безопасность.** Stateless JWT resource server с реальной проверкой issuer discovery/JWKS, `SCOPE_tcs.read` на `/api/**`, общедоступными health/OpenAPI, настраиваемым CORS только GET с предоставляемым `Warning` и Prometheus, ограниченным IPv4/IPv6 CIDR. Production self-documentation использует управляемый springdoc.
- **OpenAPI.** `tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml` генерируется из живого документа без порта. `OpenApiConfiguration` добавляет расширение динамического ввода `x-attr-criteria`, общую схему ProblemDetail и фактические контракты 400/404/503/Warning. `OpenApiIT` проверяет побайтовое равенство и семантическую полноту.
- **Резерв реплики.** Условный `ReplicaFirstDataSource` сначала проверяет реплику, кэширует health через TTL, управляемый Clock, и возвращается к настроенному primary. Оба пула Hikari связывают собственные настройки и закрываются с контекстом; без конфигурации fallback существующий единственный datasource остаётся без изменений.
- **Тестовая модель.** Реальные токены `TestJwtIssuer` со scope и без, ранний `@DynamicPropertySource` для production issuer auto-config Boot, фильтр роли `tc_query` на стороне HTTP и повторно используемые данные IdP через реальный writer.

**Тесты и ревью.** R-01…R-09 включают 76 тестов query-api, охватывающих точный JSON UC, 0/1/n спанов, критерии с точками/повторами и страницы только trace-id, TTL кэша, бизнес-операции, реальные security/CORS/CIDR, каждый код ProblemDetail с реальным тайм-аутом, управляемым блокировкой, равенство OpenAPI и fallback недоступной реплики. Полный verify оркестратора обнаружил и исправил устаревшее предположение R-03 newest-first; независимое ревью потребовало семантический OpenAPI, сохранение повторных значений, предоставление CORS Warning и очистку соглашений, всё выполнено. Окончательное ревью **APPROVE**, приёмка **ACCEPT**.

**Окончательная проверка.** `mvn verify` оркестратора и специалиста по приёмке: **BUILD SUCCESS**, все 9 модулей, **364 теста**, ноль failures/errors/skips; Spotless и каждый гейт JaCoCo зелёные (query-api 97,0 % строк / 80,8 % ветвей). Проект 03 §4.13 фиксирует новую поверхность security/fallback/OpenAPI. Реализация UI фазы 6 не начиналась. База знаний обновлена отдельно после приёмки.


### 10.9 Фаза 6 (2026-12-03)

**Как реализовано.** Автономный npm-проект `tcs-v2/tc-ui` (не модуль Maven) с точно зафиксированными React 19/TypeScript 5/Vite, React Router, TanStack Query, oidc-client-ts PKCE и сгенерированным клиентом openapi-typescript/openapi-fetch. Маршруты `/`, `/traces/:traceId?span=` и `/operations/:definition` реализуют поиск по id/атрибутам, keyset Load more, виртуализированный waterfall глубины родителей, доступный нативный drawer спана, chips/временную шкалу операций, конфигурацию во время выполнения и вход/обновление/выход/восстановление ошибок OIDC. Браузерный MSW повторно использует обработчики формы R с непрозрачными base64url cursor и точными заголовками ProblemDetail. Многоэтапная доставка Docker/nginx предоставляет fallback SPA и внедрение `/config.json` во время выполнения с no-store.

**Исправление интеграции OpenAPI.** Генерация UI выявила отсутствующую nullable-информацию в документе API. `OpenApiNullabilityConfiguration` теперь отражает фактические компоненты представления `@Nullable` в объединения type/null OpenAPI 3.1 для восьми nullable-полей, сохраняя non-null fallback root и свободную форму `AttributeView.value`. Канонический YAML перегенерирован; `OpenApiIT` проверяет байтовое и семантическое равенство, а fixture UI больше не нуждаются в двойных приведениях типов.

**Тесты и ревью.** U-01…U-06: **37 тестов Vitest/Testing Library + 6 реальных тестов/сценариев Chromium**, все независимо повторно запущены оркестратором и специалистом по приёмке. Независимое ревью UI нашло шесть проблем: восстановление silent-renew с сохранённым пользователем, поздние виртуализированные deep links/навигация с клавиатуры, контраст placeholder, готовность Lighthouse, точность MSW cursor/ProblemDetail и дублирующиеся ID ошибок; повторное ревью нашло и исправило потерю tab stop при ручной прокрутке. Окончательный вердикт **APPROVE**, приёмка **ACCEPT**.

**Окончательные гейты.** Typecheck/generation/build зелёные; Lighthouse с содержимым фактически проверенной страницы и проверками конечного URL имеет оценки **100 на поиске, трейсе/открытом drawer и временной шкале операции**; весь выданный runtime JS+CSS = **114 573 Б gzip**, ниже 300 КБ. Чистая сборка образа Docker и smoke временного nginx проверили корневые/глубокие маршруты/ресурсы/конфигурацию выполнения и удалили свои ресурсы. Полный verify бэкенда: **BUILD SUCCESS**, 9 модулей, **365 тестов**, все гейты JaCoCo зелёные (query-api 96,3 % строк / 78,1 % ветвей). Доступность внешнего IdP не утверждается детерминированными fixture OIDC; реальный сценарий Keycloak принадлежит демо 7-0. План 7-0 добавлен для запрошенного пользователем демо Compose из трёх сервисов/нагрузки/README и остаётся отдельным от принятой фазы 6.


### 10.10 Фаза 7-0 — полная демонстрация Docker Compose (2026-12-04)

**Как реализовано.** Независимый `opentelemetry-demo` теперь имеет ровно три исполняемых сервиса: `idp-service`, `account-service` и `audit-service`, каждый использует реальный стартер и явное распространение W3C. T1/T2 следуют IdP → account → audit, T3 следует IdP → audit. Типизированные аннотации коррелируют T1/T2 по `idp.auth_session_id` и T2/T3 по SHA-256 `oauth.authorization_code`; `otp.attempt` хранится, но не индексируется. Выдача второго фактора атомарна на сессию, коды привязаны к выдавшему их клиенту, состояние ограничено, и секреты никогда не попадают в атрибуты/логи. Вложенный коммит: `62332b809729d8731dd8bdc41658a2df7309fe07`.

**Выполнение.** Корневой Compose содержит начальную загрузку наименьших привилегий PostgreSQL, инициализацию топика/DLQ Kafka, migrator, ingester, query-api, realm/пользователей Keycloak, все три бизнес-сервиса, UI, генератор бизнес-нагрузки и живой verifier за профилем. Опубликованы только loopback-порты UI/query/IdP/Keycloak. Обеспечиваются health/dependency gates, ограниченные ресурсы JVM/контейнера, внутренний JWKS с проверкой общедоступного issuer/audience и отсутствие сокета Docker. Корневой и вложенный README документируют холодный запуск, сценарий UI, API, нагрузку, разработку, диагностику, безопасность и очистку.

**Нагрузка и живое доказательство.** Генератор stdlib выполняет полные workflow со сценариями 80/10/5/5, ограниченными workers/retries и graceful/finite-запусками. Каждый из трёх окончательных холодных запусков завершил **300/300 операций**; также проверены реальный сценарий Keycloak/Chromium с нулём ошибок JS, реальное продолжение DLQ, пауза/lag/восстановление PostgreSQL без дубликатов, проверки CORS/JWT и ноль OOM/перезапусков. Каждое bootstrap-задание завершилось 0, и все runtime-сервисы оставались healthy.

**Исправления ревью.** L-05 выявил и исправил отсутствующее распространение W3C. Независимое ревью нашло и исправило параллельность второго фактора, привязку code/client, неполные проверки сгенерированных секретов и отсутствующее происхождение исходников; повторное ревью дополнительно потребовало включить fingerprints остановленного фонового генератора. Окончательные проверки объединили **769/771/769** fingerprints по фоновым, конечным и verifier-потокам и нашли ноль исходных секретов в логах или любых текстовых значениях базы данных. Хеши корневого/вложенного дерева исходников были идентичны внутри и между всеми тремя запусками, и все 88 файлов доказательств на запуск были независимо проверены.

**Окончательная проверка.** Демо **27/27**, генератор **17/17**, Compose/verifier **14/14**, полный TCS reactor **365 тестов**, UI **37 Vitest +6 Chromium**, результаты Lighthouse **100/100/100**, runtime JS+CSS **114 573 Б gzip**. Независимое окончательное ревью **APPROVE**, приёмка **ACCEPT** (`agent/orchestration/reports/7-final-review.md`, `7-acceptance.md`, `7-live-complete.md`). Доказательства: `/tmp/tcs-live-phase7-complete/run{1,2,3}/`. Это конечный демонстрационный smoke, а не бенчмарк профиля M, принадлежащий пункту 7-5.


### 10.11 Фазы 7-1…7-3 — сквозные функциональные проверки (2026-12-04)

**7-1, Java E2E.** `IdpLoginE2EIT` запускает пять настоящих Spring Boot-контекстов — три бизнес-сервиса, ingester и Query API — с Testcontainers Kafka/PostgreSQL, настоящим starter, миграциями и JWT. Три HTTP-запроса входа дают ровно три распределённых трейса в защищённой операции `idp.login`; проверены сервисы, root-спаны, связи по сессии/SHA-256-хешу кода, типизированный неиндексируемый `otp.attempt`, полные представления трейсов и HTTP 401 без токена. Общая тестовая модель перенесена в test JAR account-service без цикла зависимостей. Независимое ревью выявило два дефекта сборки: классификаторы `original` присоединялись слишком поздно, а Docker не устанавливал TCS test-classpath. Исправлены фаза `package` и `deploy/docker/demo-jvm.Dockerfile`. Полный демо-reactor — **28/28 тестов**, изолированный чистый `package` и реальный `docker build --no-cache` IdP успешны; повторное ревью — **APPROVE**. Вложенный коммит: `a556f9bb2e2809a2c950c2cd1a55cacfec8a7867`. Подробности: `agent/orchestration/reports/7-1-e2e.md`.

**7-2, совместимость с Collector.** Настоящий `otel/opentelemetry-collector-contrib:0.166.0` с receiver `kafka` и `traces.encoding: otlp_proto` декодирует запись, сформированную настоящим экспортёром starter. Trace ID, span ID и значение атрибута уникальны на каждый прогон, поэтому reused Kafka не может дать ложный PASS на исторической записи. Проверены identity, service.name, значение атрибута и отсутствие error/fatal/panic в журнале Collector. Независимая повторная приёмка — **ACCEPT**. Подробности: `agent/orchestration/reports/7-2-collector.md`.

**7-3, retention.** Отдельный Compose drill использует реальные часы, окно 5 минут, партиции 1 минуту и scheduler каждые 5 секунд. Усиленные assertions требуют точные **13 спанов / 34 атрибута / 6 session-атрибутов** до границы, запрещают drop раньше вычисленной границы, проверяют полное исчезновение старых строк и операции, сохранность свежих данных до/после границы, нулевой lag и отсутствие `23514`, `55P03`, `lock timeout`, `no partition`. Новый реальный прогон продолжительностью **454,207 секунды** завершился **PASS**; старая партиция физически удалена через 4,980 секунды после ожидаемой границы, cleanup оставил ноль ресурсов проекта. Независимая повторная приёмка — **ACCEPT**. Доказательства: `/tmp/tcs-retention-drill-review-fixed/`; подробности: `agent/orchestration/reports/7-3-retention.md`.

**Общая проверка и объём.** Полный `tcs-v2/mvn verify` — **BUILD SUCCESS, 366 тестов**, все JaCoCo-гейты зелёные. Актуальный frozen-tree live `/tmp/tcs-live-functional-final-clean/` — **PASS** для L-08…L-12: root `0cc678e67eb69c72ae71e76483c62d63983cba30`, demo `a556f9bb2e2809a2c950c2cd1a55cacfec8a7867`, source-tree хеши совпадают в начале/конце; 300/300 операций, финальный lag 0, ноль совпадений секретов, evidence SHA-256 `dc8c5a89f739f638f098413bfd8aad76cfa6ca9948968e5b36f642cb4893dd9e`. Предыдущий прогон `/tmp/tcs-live-functional-final` не используется как accepted evidence: при фактических PASS функциональных проверок его provenance-гейт обнаружил параллельное изменение документации. По явному указанию пользователя Phase 7-4 failover, Phase 7-5 profile-M benchmarks и Phase 7-6 production deployment исключены из текущего объёма и остаются отложенными, а не выполненными.


**Финальная приёмка текущего функционального объёма (2026-12-05): ACCEPT.** Независимая read-only проверка подтвердила сборки, ревью Phase 7-1…7-3 и frozen-tree live-доказательства без расхождений. Итоговый отчёт: `agent/orchestration/reports/7-functional-final.md`.
