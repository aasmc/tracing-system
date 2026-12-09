# 01 — Обзор технологий для TCS v2

**Связанные документы:** [02 Высокоуровневый проект](02-high-level-design.md) · [03 Низкоуровневый проект](03-low-level-design.md) · [04 Хранение](04-storage-design.md) · [обзор технологий v1](../design-v1/01-technology-overview.md)

## Назначение

Обзор v1 (Tempo 3.x, Jaeger v2, бэкенды ClickHouse, Promscale, процессоры OTel Collector) по-прежнему актуален и здесь не повторяется. Этот документ охватывает только то, от чего зависит концепция v2:

1. модель данных трейсов OTLP и её protobuf-кодировка (§1);
2. как OpenTelemetry Java SDK, версией которого управляет Spring Boot 4.1, строит OTLP-запрос (§2);
3. как OTLP передаётся поверх Kafka в экосистеме OpenTelemetry (§3);
4. как декодировать OTLP в Java-бэкенде (§4);
5. механизмы Spring, лежащие в основе `@TraceAttributes` (§5);
6. какие уроки из существующих бэкендов сохраняет v2 (§6).

Факты проверены 2026-11-28 по источникам из §7. Утверждения, которые не удалось проверить, отмечены **(не проверено)** и охвачены spike фазы 0 в 09.

---

## 1. Модель данных и кодировка трейсов OTLP

### 1.1 Структура сообщения

OTLP 1.11.1 определяет запрос экспорта трейсов следующим образом:

```text
ExportTraceServiceRequest                     (opentelemetry.proto.collector.trace.v1)
└─ repeated ResourceSpans resource_spans = 1
   ├─ Resource resource                       attributes such as service.name, host.name
   ├─ repeated ScopeSpans scope_spans
   │  ├─ InstrumentationScope scope           name, version, attributes
   │  ├─ repeated Span spans
   │  │  ├─ bytes trace_id (16)  bytes span_id (8)  bytes parent_span_id (8 or empty)
   │  │  ├─ string trace_state   fixed32 flags
   │  │  ├─ string name          SpanKind kind
   │  │  ├─ fixed64 start_time_unix_nano  fixed64 end_time_unix_nano
   │  │  ├─ repeated KeyValue attributes   uint32 dropped_attributes_count
   │  │  ├─ repeated Event events          uint32 dropped_events_count
   │  │  ├─ repeated Link links            uint32 dropped_links_count
   │  │  └─ Status status (code, message)
   │  └─ string schema_url
   └─ string schema_url
```

`TracesData` (opentelemetry.proto.trace.v1), сообщение, предназначенное для файлов и очередей, имеет то же единственное поле `repeated ResourceSpans resource_spans = 1`. Поэтому **байты двух сообщений идентичны**, и потребитель может декодировать запись как любое из них.

Значения атрибутов имеют тип `AnyValue`: одно из `string_value`, `bool_value`, `int_value` (int64), `double_value`, `array_value`, `kvlist_value`, `bytes_value`.

### 1.2 Кодировки

- **OTLP/protobuf** (бинарная): идентификаторы — необработанные байты, время — `fixed64`. Именно её v2 помещает в Kafka.
- **OTLP/JSON**: JSON-отображение protobuf с двумя намеренными отклонениями: `traceId` и `spanId` — **шестнадцатеричные** строки без учёта регистра (не base64), а поля перечислений, такие как `kind`, — целые числа. 64-разрядные целые числа (`startTimeUnixNano`, …) — десятичные строки. Из-за отклонения с шестнадцатеричным представлением универсальный `JsonFormat` protobuf не может правильно читать идентификаторы OTLP/JSON; декодеру требуется специальная обработка. Это одна из причин, по которой v2 не использует JSON при передаче (02 ADR-01).

### 1.3 Отличия от `TraceMessage` v1

| Аспект | JSON `TraceMessage` v1 | OTLP/protobuf |
|---|---|---|
| Resource | Повторяется в каждом спане (≈ 700 Б каждый) | Один раз на `ResourceSpans` |
| Идентификаторы | Шестнадцатеричные строки | Необработанные байты |
| Время | Десятичные строки наносекунд эпохи | `fixed64` |
| Владелец схемы | Этот проект (`schemaVersion`) | OpenTelemetry (стабильный версионируемый протокол) |
| Читатели | Только TCS | Collector, Tempo, Jaeger, любой OTLP-инструмент |

---

## 2. Путь экспорта OpenTelemetry Java SDK в Spring Boot 4.1

### 2.1 Версии

Spring Boot 4.1.x управляет `opentelemetry.version` = **1.62.0** (проверено в `spring-boot-dependencies` 4.1.3). Последний апстрим-релиз — 1.68.0; стартер использует версию, управляемую Boot, поэтому никогда не смешивает версии SDK с приложением.

`spring-boot-starter-opentelemetry` 4.1.2 зависит от `io.opentelemetry:opentelemetry-exporter-otlp` (scope runtime), который приносит `opentelemetry-exporter-otlp-common` и `opentelemetry-exporter-common`. Поэтому классы маршалинга из §2.3 уже находятся в runtime classpath каждого приложения; стартеру нужно лишь объявить `opentelemetry-exporter-otlp-common` со scope compile.

### 2.2 Конвейер спанов

```text
Tracer → SdkSpan → SpanProcessor.onEnd → BatchSpanProcessor queue (max 2048)
      → every scheduleDelay (5 s) or 512 spans → SpanExporter.export(Collection<SpanData>)
```

- `BatchSpanProcessor` вызывает `export` из одного рабочего потока и ждёт до `exporterTimeout` возвращённый `CompletableResultCode`.
- Спаны, отброшенные из-за заполнения очереди, теряются в источнике; они никогда не достигают экспортёра.
- Пакет смешивает спаны многих трейсов. Спаны одного трейса могут быть распределены по нескольким пакетам, поэтому бэкенд всегда видит трейсы фрагментами.

### 2.3 Маршалинг: `TraceRequestMarshaler`

OTLP-экспортёры строят запросы с помощью маршалеров из `io.opentelemetry.exporter.internal.otlp.traces` (артефакт `opentelemetry-exporter-otlp-common`). Проверено в jar 1.62.0:

```java
// io.opentelemetry.exporter.internal.otlp.traces.TraceRequestMarshaler
public static TraceRequestMarshaler create(Collection<SpanData> spans);

// inherited from io.opentelemetry.exporter.internal.marshal.Marshaler (artifact opentelemetry-exporter-common)
public final void writeBinaryTo(OutputStream out) throws IOException;   // protobuf
public final void writeJsonTo(OutputStream out) throws IOException;     // OTLP/JSON
public abstract int getBinarySerializedSize();
```

`create` группирует спаны по `Resource`, а затем по `InstrumentationScopeInfo`, создавая полный `ExportTraceServiceRequest`. Тот же jar также содержит `LowAllocationTraceRequestMarshaler` (многоразовый, используемый режимом низких аллокаций экспортёров) и маршалеры отдельных сообщений (`ResourceSpansMarshaler`, `SpanMarshaler`, …).

Пакет назван `internal`: на него не распространяются гарантии стабильности API SDK. Риски и меры их снижения описаны в 02 ADR-01 и 03 §2.4: версия зафиксирована Boot, а контрактный тест декодирует вывод при каждой сборке.

**Рассмотренная альтернатива:** вручную отображать `SpanData` на сгенерированные классы `opentelemetry-proto`. Это добавляет `protobuf-java` в classpath каждого микросервиса (частый источник конфликтов версий) и примерно 200 строк отображения, которое SDK уже поддерживает. Для стартера отклонено; бэкенд использует `opentelemetry-proto` для декодирования (§4).

### 2.4 Прецедент: Kafka-экспортёр `opentelemetry-java-contrib`

`io.opentelemetry.contrib:opentelemetry-kafka-exporter` содержит `KafkaSpanExporter` и `SpanDataSerializer implements Serializer<Collection<SpanData>>`. Сериализатор строит `ExportTraceServiceRequest` из `ResourceSpansMarshaler.create(spans)` и возвращает `toByteArray()`. Таким образом, сам проект OpenTelemetry использует внутренние маршалеры для помещения OTLP/protobuf в Kafka. Уровень его стабильности не удалось прочитать в README **(не проверено)**.

Стартер не использует этот артефакт, потому что он не группирует по trace id (ключ trace id отсутствует) и не предоставляет точку расширения для заголовков searchable-ключей; экспортёр стартера занимает около 100 строк.

---

## 3. OTLP поверх Kafka в OpenTelemetry Collector

Collector-contrib v0.166.0 (выпущен 2026-11-24). Оба компонента имеют статус **beta** для трейсов.

### 3.1 `kafkaexporter`

| Параметр | Значение по умолчанию | Значение |
|---|---|---|
| `encoding` | `otlp_proto` | Также `otlp_json`; для трейсов также `jaeger_proto`, `jaeger_json`, `zipkin_proto`, `zipkin_json` |
| `traces.topic` | `otlp_spans` | Целевой топик |
| `partition_traces_by_id` | `false` | Если true, trace id является ключом записи. В README не указан байтовый формат ключа **(не проверено)** |
| `record_headers` | `{}` | Статические заголовки каждой записи |
| `include_metadata_keys` | `[]` | Метаданные запроса, копируемые в заголовки |
| `signal_header` | `false` | Добавляет заголовок `otelcol.signal` |

При настроенных собственных trace propagators Collector экспортёр также внедряет заголовки `traceparent` / `tracestate`.

### 3.2 `kafkareceiver`

| Параметр | Значение по умолчанию | Значение |
|---|---|---|
| `traces.topics` | `[otlp_spans]` | Список топиков |
| `encoding` | `otlp_proto` | «Полезная нагрузка декодируется как OTLP Protobuf»; также `otlp_json`, `zipkin_*`, устаревшие `jaeger_*` |

Поскольку `ExportTraceServiceRequest` и `TracesData` побайтово идентичны (§1.1), запись v2 является допустимой полезной нагрузкой `otlp_proto` независимо от того, какое из двух сообщений декодирует receiver. Для чтения топика TCS Collector требуется только `traces: {topics: [otlp-traces]}`.

### 3.3 Что заимствует стартер

- Кодировку `otlp_proto` (значение по умолчанию в экосистеме).
- Ключ = trace id, как при `partition_traces_by_id: true`. Стартер фиксирует формат ключа как 32 шестнадцатеричных символа в нижнем регистре (форма `SpanData.getTraceId()` из SDK).
- Дополнительная информация помещается в **заголовки**, как Collector делает с `record_headers` и `signal_header`; значение остаётся чистым OTLP.
- Имя топика остаётся `otlp-traces` (настраивается), а не `otlp_spans`.

---

## 4. Декодирование OTLP в бэкенде

- **Артефакт:** `io.opentelemetry.proto:opentelemetry-proto` **1.11.1-alpha** (последний на Maven Central, 2026-09-29). Он содержит классы, сгенерированные из `.proto`-файлов OTLP, и зависит от `com.google.protobuf:protobuf-java`. Суффикс `-alpha` относится к упаковке Java-артефакта; сам протокол трейсов стабилен.
- **API:** `ExportTraceServiceRequest.parseFrom(byte[])` (или `TracesData.parseFrom`), затем `getResourceSpansList()`, `getScopeSpansList()`, `getSpansList()`. Идентификаторы имеют тип `ByteString`: `trace_id` — 16 байт, `span_id` — 8 байт, `parent_span_id` — 0 или 8 байт.
- **Валидация** — обязанность бэкенда: protobuf принимает trace id любой длины. Записи с недопустимой длиной id, полностью нулевым id или `end < start` отклоняются как poison (03 §3.6).
- В тестах те же классы декодируют то, что произвёл стартер, что делает их контрактным тестом стартера.

---

## 5. Механизмы Spring, лежащие в основе `@TraceAttributes`

| Механизм | Использование в стартере |
|---|---|
| `@java.lang.annotation.Repeatable(TraceAttributes.class)` на `@TraceAttribute` | Позволяет методу иметь несколько `@TraceAttribute`. Компилятор сохраняет две или более из них внутри контейнера `@TraceAttributes`, чей элемент **должен** называться `value`, чтобы контейнер был принят `@Repeatable`. |
| `DefaultPointcutAdvisor` с `AnnotationMatchingPointcut(null, TraceAttribute.class, true)` ∪ аналогичным для `TraceAttributes` | Метод с одной аннотацией содержит `@TraceAttribute`; метод с несколькими содержит только контейнер, поэтому pointcut должен соответствовать обоим. `checkInherited = true` также сопоставляет аннотации, объявленные на методах интерфейса или суперкласса. Pointcut AspectJ `@annotation(…)` этого не делает: он видит только аннотации метода реализации (spike 0-15 фазы 0). |
| `AnnotatedElementUtils.findMergedRepeatableAnnotations(method, TraceAttribute.class)` | Возвращает аннотации из обеих форм в порядке объявления, включая аннотации на методах интерфейса при поиске по наиболее конкретному методу (`AopUtils.getMostSpecificMethod`). |
| `MethodBasedEvaluationContext` (spring-context) | Контекст SpEL, который лениво разрешает `#paramName` (требуется `-parameters`, включаемый parent Boot), `#p0` и `#a0`. Тот же механизм обеспечивает ключи `@Cacheable`. |
| Паттерн `CachedExpressionEvaluator` | Выражения разбираются один раз для пары (метод, выражение) и кэшируются. |

---

## 6. Уроки, заимствованные у существующих бэкендов

| Урок | Источник | Использование в v2 |
|---|---|---|
| Kafka как write-ahead log; инжесторы фиксируют смещения после долговечной записи | Tempo 3.x «Rhythm», Jaeger ingester | ADR-02 |
| Частичные трейсы — норма; собирать во время чтения | Collector `groupbytrace`, Tempo | Таблица заголовков трейсов отсутствует; сводка во время чтения (ADR-04) |
| Индексировать только выбранные атрибуты | Выделенные столбцы Tempo, индексы тегов Jaeger | Searchable-ключи, объявляемые производителем (ADR-05) |
| Retention путём удаления целых временных buckets | Блоки Tempo, чанки Promscale, TTL ClickHouse по партициям | Concrete OpenSearch indices по `receivedAt`, удаляемые целиком (ADR-03) |
| Отделять resource от спанов | Сам OTLP, resource экспортёра ClickHouse | Документ `resource` с deterministic ID по хешу содержимого |
| DLQ для poison-входа | Jaeger ingester, Spring Kafka | `otlp-traces.dlq` |
| Поиск трейса по id затрагивает только временной диапазон трейса | Tempo (временные диапазоны блоков), Jaeger Cassandra | Read alias ограничивает живые ordinary buckets; типичное окно занимает ≤ 8 buckets |

То, чего не предлагает ни один из этих инструментов и что добавляет TCS v2, — **представление бизнес-операции**: объединение трейсов, у которых нет общего trace id или span link, но есть общие бизнес-ключи, с alias-ключами, связывающими шаги (02 ADR-06).

---

## 7. Источники

- Спецификация OTLP 1.11.1: https://opentelemetry.io/docs/specs/otlp/
- Collector-contrib `kafkaexporter`: https://github.com/open-telemetry/opentelemetry-collector-contrib/blob/main/exporter/kafkaexporter/README.md
- Collector-contrib `kafkareceiver`: https://github.com/open-telemetry/opentelemetry-collector-contrib/blob/main/receiver/kafkareceiver/README.md
- Релизы Collector-contrib (v0.166.0): https://github.com/open-telemetry/opentelemetry-collector-contrib/releases
- opentelemetry-java (последняя 1.68.0), `exporters/otlp/common`: https://github.com/open-telemetry/opentelemetry-java/tree/main/exporters/otlp/common
- opentelemetry-java-contrib `kafka-exporter`, `SpanDataSerializer`: https://github.com/open-telemetry/opentelemetry-java-contrib/tree/main/kafka-exporter
- `opentelemetry-proto` на Maven Central: https://repo1.maven.org/maven2/io/opentelemetry/proto/opentelemetry-proto/maven-metadata.xml
- Локальная проверка: `opentelemetry-exporter-otlp-common-1.62.0.jar` (список классов, `javap` для `TraceRequestMarshaler` и `Marshaler`), `spring-boot-dependencies-4.1.3.pom`, `spring-boot-starter-opentelemetry-4.1.2.pom`
