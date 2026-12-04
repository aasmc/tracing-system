# 05 — TCS v2: доменная модель

**Связанные документы:** [02 Высокоуровневый проект](02-high-level-design.md) · [03 Низкоуровневый проект](03-low-level-design.md) · [04 Хранение](04-storage-design.md) · [08 ER-диаграммы](08-er-diagrams.md) · [доменная модель v1](../design-v1/05-domain-model.md)

Домен v2 значительно меньше домена v1: нет обогащения, агрегата конфигурации с ревизиями, сохраняемой бизнес-операции и уровня digest. Остаются (а) модель данных трейсов, взятая из OTLP, (б) правила, определяющие, что хранить, индексировать и сохранять, и (в) обход бизнес-операции.

Всё в этом документе находится в `tc-domain` (`ru.aasmc.tracing.collector.domain`), представляет собой обычную Java 25 без зависимостей от фреймворков и тестируется обычным JUnit (09, фаза 1).

---

## 1. Единый язык

| Термин | Значение |
|---|---|
| **Спан (Span)** | Один спан OTLP: операция с trace id, span id, необязательным родителем, временем, видом, статусом, атрибутами, событиями и связями. |
| **Трейс (Trace)** | Все спаны с одним trace id в пределах окна retention. Собирается во время чтения; никогда не хранится как единое целое. |
| **Фрагмент / запись** | Одна запись Kafka из `otlp-traces`: `ExportTraceServiceRequest`, содержащий часть спанов одного трейса. Трейс обычно поступает в виде нескольких фрагментов. |
| **Время получения** (`received_at`) | Временная метка записи Kafka фрагмента, в котором поступил спан. Определяет партицию и истечение срока. |
| **Ресурс (Resource)** | Ресурс OTLP фрагмента (имя сервиса, экземпляр, хост, …), хранимый один раз для каждого различного содержимого. |
| **Окно retention** | Как долго хранятся спаны, отсчитывается от времени получения (по умолчанию 1 ч). |
| **Ширина партиции** | Временной диапазон одной партиции хранения (по умолчанию 10 мин). |
| **Searchable-атрибут** | Атрибут спана, ключ которого объявлен searchable для записи (заголовками производителя или конфигурацией TCS). Его значения индексируются. |
| **Индексируемое значение** | Каноническая текстовая форма значения searchable-атрибута, по одной на скалярное значение. |
| **Критерий** | `(key, value)` в поиске; поиск находит трейсы, удовлетворяющие всем его критериям. |
| **Определение бизнес-операции** | Именованный упорядоченный список ключей корреляции; первый — **первичный ключ**. Конфигурация, а не данные. |
| **Ключ корреляции** | Ключ атрибута, идентифицирующий одну бизнес-операцию в разных трейсах (например, `idp.auth_session_id`, `oauth.authorization_code`). |
| **Корреляция** | Одно вхождение значения ключа корреляции в спане: `(trace, span, key, value, start)`. |
| **Бизнес-операция** | Множество трейсов, связанных общими значениями корреляции одного определения. Вычисляется по требованию. |
| **Первичное значение** | Значение первичного ключа определения внутри бизнес-операции; используется как отображаемый идентификатор операции. |
| **Обход** | Вычисление бизнес-операции в ширину, начиная с трейса или значения. |
| **Усечённый результат** | Результат, сокращённый настроенным пределом (спанов на трейс, трейсов на операцию, раундов обхода). |

---

## 2. Контексты

```mermaid
flowchart LR
    subgraph producer[Producer context — starter]
        TA[TraceAttribute / TraceAttributes]
        SK[SearchableAttributeKeys]
    end
    subgraph ingestion[Ingestion context — tc-ingester]
        OD[OTLP decoding]
        RW[RetentionWindow]
        SS[SearchableKeys selection]
        IV[IndexedValues]
    end
    subgraph query[Trace query context — tc-query-api]
        TS[TraceSummary]
        TQ[AttributeQuery]
    end
    subgraph linking[Business operation context — tc-query-api]
        BD[BusinessOperationDefinition]
        OL[OperationLinker]
        BO[BusinessOperation]
    end
    producer -- "published language: OTLP/protobuf + tcs-searchable-attribute headers" --> ingestion
    ingestion -- "shared kernel: TraceId, SpanId, AttributeValue, Span" --> query
    query -- "shared kernel" --> linking
```

- **Producer → Ingestion** — опубликованный язык: OTLP принадлежит OpenTelemetry; единственный специфичный для TCS элемент — повторяющийся заголовок `tcs-searchable-attribute`.
- **Общее ядро** (`domain.trace`, `domain.attribute`): идентификаторы, значения атрибутов, спаны, используемые каждым модулем TCS.
- Контекст бизнес-операции зависит от контекста запросов только через порт `CorrelationLookup` (§4.3).

Пакеты:

| Пакет | Содержимое |
|---|---|
| `domain.trace` | `TraceId`, `SpanId`, `Span`, `SpanKind`, `StatusCode`, `SpanStatus`, `SpanEvent`, `SpanLink`, `DroppedCounts`, `EpochNanos`, `Resource`, `ResourceHash`, `InstrumentationScope`, `SpanWithService`, `TraceSummary` |
| `domain.attribute` | `AttributeValue`, `Attributes`, `SearchableKeys`, `IndexedValues` |
| `domain.retention` | `RetentionWindow` |
| `domain.operation` | `BusinessOperationDefinition`, `KeyValue`, `Correlation`, `BusinessOperation`, `OperationLinker`, `CorrelationLookup`, `WalkLimits`, `WalkStart` |
| `domain` | `DomainViolationException`, `ViolationCode` |

**Отклонение (фаза 1).** Ключи — обычные `String` (без `AttributeKey`), а flags спана — `int` OTLP (без `TraceFlags`); ни для одного не было правила, которое нужно обеспечивать. `AttributeCriterion` добавляется с вариантом использования поиска в фазе 3. Отсутствующий (`null`) аргумент — ошибка программирования и выбрасывает `NullPointerException`; `DomainViolationException` с `ViolationCode` (`INVALID_TRACE_ID`, `INVALID_SPAN_ID`, `INVALID_TIME`, `INVALID_SPAN`, `INVALID_TRACE_SUMMARY`, `INVALID_RETENTION_WINDOW`, `INVALID_OPERATION_DEFINITION`, `INVALID_WALK_LIMITS`, `KEY_NOT_IN_DEFINITION`) зарезервирован для нарушенных правил.

---

## 3. Объекты-значения

### 3.1 `TraceId` и `SpanId`

```java
public record TraceId(long high, long low) implements Comparable<TraceId> {   // unsigned order = PostgreSQL uuid order
    public TraceId {
        if (high == 0 && low == 0) throw violation(INVALID_TRACE_ID, "trace id must not be all zero");
    }
    public static TraceId fromBytes(byte[] bytes);   // exactly 16 bytes
    public static TraceId parse(String hex);         // exactly 32 hex characters, any case
    public static TraceId fromUuid(UUID uuid);
    public String toHex();                           // 32 lowercase characters
    public UUID toUuid();
}

public record SpanId(long value) implements Comparable<SpanId> {               // unsigned order
    public SpanId {
        if (value == 0) throw violation(INVALID_SPAN_ID, "span id must not be zero");
    }
    public static SpanId fromBytes(byte[] bytes);    // exactly 8 bytes
    public static Optional<SpanId> parentFromBytes(byte[] bytes);   // empty array or 8 zero bytes → empty
    public static SpanId parse(String hex);          // exactly 16 hex characters
    public String toHex();
}
```

Инварианты — правила OTLP (ненулевые значения, фиксированная длина). Это внешние форматы, поэтому они зафиксированы в коде.

### 3.2 Время

- `EpochNanos(long value)`: неотрицательные наносекунды с эпохи; `toInstant()`; `toMicrosInstant()` для хранения.
- Длительность спана — `end − start` наносекунд; `end < start` является нарушением (`INVALID_TIME`).

### 3.3 Атрибуты

```java
public sealed interface AttributeValue {
    record StringValue(String value) implements AttributeValue {}
    record BoolValue(boolean value) implements AttributeValue {}
    record IntValue(long value) implements AttributeValue {}
    record DoubleValue(double value) implements AttributeValue {}
    record ArrayValue(List<AttributeValue> values) implements AttributeValue {}
    record KeyValueListValue(Attributes values) implements AttributeValue {}
    record EmptyValue() implements AttributeValue {}             // an OTLP AnyValue with no field set
    record BytesValue(byte[] value) implements AttributeValue {}   // equals/hashCode by content, copied in and out
}

public record Attributes(SequencedMap<String, AttributeValue> values) {   // producer's order, unmodifiable
    public Optional<AttributeValue> get(String key);
}
```

Значения double сохраняются как отправлены, включая NaN и бесконечности (OTLP разрешает их; JSON-отображение слоя хранения определяет, как их записывать).

### 3.4 `SearchableKeys` и `IndexedValues`

```java
/** The attribute keys whose values are indexed for one record. */
public record SearchableKeys(Set<String> keys) {
    /** Keys declared by the record's producer plus keys configured in TCS. */
    public static SearchableKeys of(Collection<String> declaredByProducer, Collection<String> configured);
    public boolean contains(String key);
}

/** Canonical text forms of one attribute value, as stored in and searched against the attribute index. */
public final class IndexedValues {
    public static List<String> of(AttributeValue value, int maxLength);
}
```

Правила `IndexedValues.of`:

| Значение | Результат |
|---|---|
| `StringValue` | `[value]` |
| `BoolValue` | `["true"]` / `["false"]` |
| `IntValue` | `[Long.toString(value)]` |
| `DoubleValue` | `[Double.toString(value)]` |
| `ArrayValue` | Конкатенация результатов скалярных элементов; вложенные массивы и карты пропускаются |
| `KeyValueListValue`, `BytesValue`, `EmptyValue` | `[]` |
| Любой результат длиннее `maxLength` символов (кодовых точек Unicode) | Отбрасывается |

Инжестор дополнительно ограничивает количество индексируемых значений на спан (`max-values-per-span`); ограничение применяется вызывающей стороной, поэтому `IndexedValues` остаётся чистой функцией одного значения.

### 3.5 `RetentionWindow`

```java
public record RetentionWindow(Duration window, Duration partitionWidth, Duration partitionsAhead,
                              Duration dropGrace, Duration futureTolerance) {

    /** Start of the partition that contains {@code now − window}: older records are not stored. */
    public Instant expiryBoundary(Instant now);

    public boolean isExpired(Instant receivedAt, Instant now) {
        return receivedAt.isBefore(expiryBoundary(now));
    }

    public boolean isTooFarInFuture(Instant receivedAt, Instant now) {
        return receivedAt.isAfter(now.plus(futureTolerance));
    }

    /** Partitions ending at or before this instant may be dropped; never after the expiry boundary. */
    public Instant dropBoundary(Instant now) {
        Instant windowAndGraceAgo = now.minus(window).minus(dropGrace);
        Instant expiryBoundary = expiryBoundary(now);
        return windowAndGraceAgo.isBefore(expiryBoundary) ? windowAndGraceAgo : expiryBoundary;
    }

    /** Partitions must exist up to this instant. */
    public Instant coverUntil(Instant now) {
        return now.plus(partitionsAhead);
    }
}
```

Границы партиций кратны `partitionWidth` и отсчитываются от `GRID_ORIGIN = 2000-01-01T00:00:00Z`, начала `date_bin` в функциях партиций (04 §7.1), поэтому Java и SQL согласуются при любой ширине.

Инварианты (проверяются в конструкторе, значения поступают из конфигурации):

- все длительности положительны, `dropGrace` может быть нулём;
- `partitionWidth` — целое число микросекунд, разрешение временных меток базы данных;
- `futureTolerance < partitionsAhead`, поэтому запись, принятая как «не слишком далеко в будущем», всегда имеет партицию;
- `window ≥ partitionWidth`.

**Ключевое свойство (проверено тестом):** для каждого `now` каждая партиция, которую `dropBoundary(now)` разрешает удалить, заканчивается на `expiryBoundary(now)` или раньше. Ограничение границей истечения обеспечивает это напрямую; оно необходимо, потому что партиция, созданная с более ранней шириной, может заканчиваться вне сетки текущей ширины, где одно `now − window − grace` уже могло бы её пройти. Поэтому инжестор никогда не вставляет в партицию, которую maintainer может удалить.

### 3.6 `Resource`, `ResourceHash`, `InstrumentationScope`

```java
public record Resource(Attributes attributes, String schemaUrl) {
    public String serviceName();   // attribute service.name when it is a non-empty string, else "unknown_service"
}

public record ResourceHash(long value) {
    /** First 8 bytes of SHA-256 over len(encoded) as 4 bytes big-endian, the encoded resource and the UTF-8 schema URL. */
    public static ResourceHash of(byte[] encodedResource, String schemaUrl);
}

public record InstrumentationScope(String name, String version, Attributes attributes) {}
```

Хеш вычисляется по protobuf-байтам в инжесторе (где они существуют); доменная функция только принимает байты, поэтому не имеет зависимости от protobuf.

### 3.7 `Span`

```java
public record Span(
        TraceId traceId, SpanId spanId, @Nullable SpanId parentSpanId,
        String name, SpanKind kind, EpochNanos start, EpochNanos end,
        SpanStatus status, int flags, String traceState,
        Attributes attributes, List<SpanEvent> events, List<SpanLink> links,
        DroppedCounts dropped) {
    public Span {
        if (end.value() < start.value()) throw violation(INVALID_TIME, "span ends before it starts");
        if (spanId.equals(parentSpanId)) throw violation(INVALID_SPAN, "span is its own parent");
    }
    public long durationNanos();
    public boolean isRoot();       // no parent
    public boolean isError();      // status code ERROR
}
```

**Отклонение (ревью фазы 3).** `parentSpanId` — компонент record `@Nullable SpanId`, а не `Optional<SpanId>`: соглашения разрешают `Optional` только как тип возвращаемого значения. `Span.parent()` возвращает `Optional<SpanId>` для вызывающих сторон, которым это нужно; `SpanId.parentFromBytes` не изменён.

`SpanKind` (UNSPECIFIED, INTERNAL, SERVER, CLIENT, PRODUCER, CONSUMER) и `StatusCode` (UNSET, OK, ERROR) содержат числовые коды OTLP, используемые при хранении; `fromCode` отображает код, неизвестный этой версии, на UNSPECIFIED / UNSET, поэтому более новый производитель никогда не отправляет из-за него запись в DLQ. `DroppedCounts`, `SpanEvent.droppedAttributes` и `SpanLink.droppedAttributes` имеют тип `long`, потому что OTLP отправляет количества как беззнаковые 32-разрядные числа. `SpanStatus.message` и `traceState` равны `""` при отсутствии, как в protobuf.

---

## 4. Агрегаты и сервисы

### 4.1 `TraceSummary` (модель чтения)

```java
public record TraceSummary(
        TraceId traceId, String rootServiceName, String rootSpanName, boolean rootSpanFound,
        Instant start, Instant end, int spanCount, int errorCount, SortedSet<String> serviceNames) {

    /** Summary of the spans of one trace; the spans may be any subset of the trace. */
    public static TraceSummary of(List<SpanWithService> spans);   // SpanWithService(String serviceName, Span span)
}
```

Правила:

1. **Корневой** — самый ранний по началу спан без родителя; ничьи разрешаются по span id (беззнаковый порядок).
2. Если ни один спан не лишён родителя (корневой фрагмент не поступил или истёк), его заменяет самый ранний спан, а `rootSpanFound = false`.
3. `start` = самое раннее начало; `end` = самое позднее завершение; `spanCount`, `errorCount` и `serviceNames` вычисляются по всем спанам.
4. Сводка одинакова при любом порядке входных данных (проверено перестановками).

Query API вычисляет ту же сводку в SQL для страниц поиска (04 §8.4); тест проверяет, что оба способа дают равные результаты для одних спанов.

### 4.2 `BusinessOperationDefinition`

```java
public record BusinessOperationDefinition(String name, String description, List<String> keys) {
    public BusinessOperationDefinition {
        // name non-blank; keys non-empty, non-blank, unique
    }
    public String primaryKey() { return keys.getFirst(); }
    public boolean hasKey(String key);
}
```

Состояний жизненного цикла нет: определение существует, пока находится в конфигурации. Его изменение меняет результат следующего обхода.

### 4.3 `OperationLinker` и порт `CorrelationLookup`

```java
public record KeyValue(String key, String value) {}

public record Correlation(TraceId traceId, SpanId spanId, String key, String value, Instant spanStart) {}

public sealed interface WalkStart {
    record FromTrace(TraceId traceId) implements WalkStart {}
    record FromValue(KeyValue value) implements WalkStart {}
}

public record WalkLimits(int maxTraces, int maxRounds) {}          // positive, maxTraces < Integer.MAX_VALUE (one more is looked up); from configuration

public interface CorrelationLookup {
    Set<TraceId> tracesWith(Collection<KeyValue> values, int limit);
    List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys);
}

public final class OperationLinker {
    public OperationLinker(CorrelationLookup lookup, WalkLimits limits);
    public BusinessOperation link(BusinessOperationDefinition definition, WalkStart start);
}
```

```java
public record BusinessOperation(
        BusinessOperationDefinition definition,
        SortedSet<TraceId> traces,        // sorted by id
        List<Correlation> correlations,   // every correlation found on the traces, for the definition's keys;
                                          // sorted by trace, span start, span, key, value, so equal content is equal
        boolean truncated) {

    public SortedSet<String> primaryValues();          // values of definition.primaryKey()
    public List<Correlation> correlationsOf(TraceId traceId);
    public boolean isEmpty();                           // no correlations at all
}
```

**Правила обхода** (алгоритм в 03 §4.9.2):

1. Начало `FromValue` должно использовать один из ключей определения (`KEY_NOT_IN_DEFINITION`).
2. Следуют только ключи определения. Два определения никогда не смешиваются, даже если имеют общий ключ.
3. Каждый раунд добавляет трейсы, достижимые через вновь найденные значения, затем значения, найденные на вновь добавленных трейсах.
4. Обход заканчивается, когда раунд ничего нового не находит, после `maxRounds` раундов или когда стало бы известно более `maxTraces` трейсов; в последних двух случаях `truncated = true`. На пределе трейсов обход сохраняет новые трейсы с наименьшими идентификаторами (и всё равно загружает их значения), поэтому усечённая операция детерминирована.
5. Результат не зависит от порядка поступления трейсов и порядка, в котором lookup возвращает строки (проверено перестановками фиктивного lookup).
6. Трейс, не содержащий значения определения, даёт пустую операцию (`isEmpty()`), которую API сообщает как «не входит в эту операцию».

**Зачем порт.** Алгоритм — интересная логика; с портом он тестируется обычным JUnit с lookup в памяти (все порядки IdP, hub, циклы, пределы), а SQL за портом тестируется один раз в `tc-persistence` с Testcontainers.

### 4.4 Диаграмма классов

```mermaid
classDiagram
    class TraceId { +long high; +long low; +fromBytes(byte[]); +parse(String); +toHex() }
    class SpanId { +long value; +fromBytes(byte[]); +parse(String); +toHex() }
    class Span {
        +TraceId traceId
        +SpanId spanId
        +SpanId parentSpanId  // @Nullable
        +String name
        +SpanKind kind
        +EpochNanos start
        +EpochNanos end
        +SpanStatus status
        +Attributes attributes
        +List~SpanEvent~ events
        +List~SpanLink~ links
        +durationNanos() long
        +isRoot() boolean
    }
    class Attributes { +Map~String, AttributeValue~ values }
    class AttributeValue { <<sealed>> }
    class Resource { +Attributes attributes; +String schemaUrl; +serviceName() }
    class ResourceHash { +long value }
    class InstrumentationScope { +String name; +String version }
    class SearchableKeys { +contains(String) boolean }
    class IndexedValues { +of(AttributeValue, int) List~String~ }
    class RetentionWindow { +isExpired(Instant, Instant); +dropBoundary(Instant); +coverUntil(Instant) }
    class TraceSummary { +of(List) TraceSummary }
    class BusinessOperationDefinition { +String name; +List~String~ keys; +primaryKey() }
    class OperationLinker { +link(definition, start) BusinessOperation }
    class CorrelationLookup { <<interface>> +tracesWith(values, limit); +valuesOf(traces, keys) }
    class BusinessOperation { +Set~TraceId~ traces; +List~Correlation~ correlations; +boolean truncated }
    class Correlation { +TraceId traceId; +SpanId spanId; +String key; +String value; +Instant spanStart }

    Span --> TraceId
    Span --> SpanId
    Span --> Attributes
    Attributes --> AttributeValue
    Resource --> Attributes
    IndexedValues ..> AttributeValue
    TraceSummary ..> Span
    OperationLinker --> CorrelationLookup
    OperationLinker ..> BusinessOperationDefinition
    OperationLinker ..> BusinessOperation
    BusinessOperation --> Correlation
    Correlation --> TraceId
```

---

## 5. Доменные события

В v2 нет сохраняемых или публикуемых доменных событий. Факты, на которые реагирует система, — записи Kafka (вход) и часы (обслуживание партиций). Наблюдаемые результаты — метрики (03 §3.11).

---

## 6. Отображение: OTLP → домен → таблицы

### 6.1 Уровень записи

| Источник | Домен | Таблица / столбец |
|---|---|---|
| Временная метка записи Kafka | `Instant receivedAt` | `span.received_at`, `trace_attribute.received_at`, `resource.last_seen_at` |
| Заголовок `tcs-searchable-attribute` (повторяющийся) | `SearchableKeys` (с настроенными ключами) | Определяет строки `trace_attribute` |
| Ключ записи | — (проверяется против полезной нагрузки, только метрика) | — |
| `ResourceSpans.resource` | `Resource`, `ResourceHash` | `resource.*`, `span.resource_hash`, `span.service_name` |
| `ScopeSpans.scope` | `InstrumentationScope` | `span.scope_name`, `scope_version`, `scope_attributes` |

### 6.2 Уровень спана

| Поле OTLP `Span` | Домен | Столбец |
|---|---|---|
| `trace_id` | `TraceId` | `trace_id uuid` |
| `span_id` | `SpanId` | `span_id bigint` |
| `parent_span_id` | `@Nullable SpanId` | `parent_span_id bigint NULL` |
| `trace_state` | `String` | `trace_state` |
| `flags` | `int` | `flags` |
| `name` | `String` | `name` |
| `kind` | `SpanKind` | `kind smallint` |
| `start_time_unix_nano` | `EpochNanos` | `start_time timestamptz` (µs) |
| `end_time_unix_nano` | `EpochNanos` | `duration_ns = end − start` |
| `attributes` | `Attributes` | `attributes jsonb`; searchable также строки `trace_attribute` |
| `events` | `List<SpanEvent>` | `events jsonb` |
| `links` | `List<SpanLink>` | `links jsonb` |
| `dropped_*_count` | `DroppedCounts` | `dropped_counts jsonb` (только при ненулевом значении) |
| `status` | `SpanStatus` | `status_code`, `status_message` |

### 6.3 Производные во время чтения

| Производное | Из | Где |
|---|---|---|
| `TraceSummary` | Спаны трейса | `TraceSummary.of`, SQL 04 §8.4 |
| `BusinessOperation` | Строки `trace_attribute` ключей определения | `OperationLinker` + 04 §8.6 |

---

## 7. Сквозные правила

1. **Спаны неизменяемы.** Ничто не обновляет спан после вставки; повторное воспроизведение ничего не вставляет.
2. **Запись — всё или ничего.** Если один спан недопустим, вся запись попадает в DLQ (03 §3.6).
3. **Возможность поиска определяется для каждой записи** во время приёма. Ключ, ставший searchable позже, является searchable только для записей, принятых после этого (backfill в v2 отсутствует; при окне в один час разрыв сам закрывается в течение часа).
4. **Истечение определяется временем получения**, а не временем спана. Трейс, чьи фрагменты поступили с разницей 30 мин, теряет первый фрагмент на 30 мин раньше последнего; затем представление трейса показывает частичный трейс (`rootSpanFound = false`).
5. **Бизнес-операции существуют, только пока существуют их трейсы.** Когда фрагмент T1 истекает, операция, начатая с T3, больше не достигает T1, если другой сохранившийся трейс не содержит значений T1.
6. **В домене нет правила PII.** Значения хранятся как отправлены; хеширование секретов — ответственность производителя (03 §2.6).
