# otlp-kafka-export-tracing-starter

Starter Spring Boot 4.1 для сервисов, отправляющих трейсы в Trace Collector System (TCS). Он заменяет экспорт трейсов Spring Boot по OTLP HTTP/gRPC экспортом в Kafka и позволяет методам сервисов декларативно добавлять атрибуты спанов.

## Использование

```xml
<dependency>
    <groupId>ru.aasmc</groupId>
    <artifactId>otlp-kafka-export-tracing-starter</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```yaml
tcs:
  tracing:
    enabled: true                            # по умолчанию; false отключает экспорт Kafka
    topic: otlp-traces                       # по умолчанию
    searchable-attribute-keys: [tenant]      # ключи, задаваемые другим кодом, которые TCS должен индексировать
    kafka:                                   # полная конфигурация Spring Boot Kafka, независимая от spring.kafka
      bootstrap-servers: kafka:9092
      producer:
        compression-type: zstd               # рекомендуется
        properties:
          max.block.ms: 5000                 # по умолчанию; время ожидания отправки при недоступном брокере

management:
  tracing:
    sampling:
      probability: 1.0                       # значение starter по умолчанию; собственное значение Spring Boot — 0.1
  opentelemetry:
    tracing:
      export:                                # batch span processor Spring Boot, передающий спаны экспортёру Kafka
        schedule-delay: 5s
        max-batch-size: 512
        max-queue-size: 2048
        timeout: 30s
```

Пока `tcs.tracing.enabled` равен `true`, starter задаёт два значения по умолчанию:
- `management.tracing.export.otlp.enabled=false`, отключающее собственный OTLP-экспортёр Spring Boot;
- `management.tracing.sampling.probability=1.0`.

Оба имеют самый низкий приоритет, поэтому явные значения приложения побеждают.

**Как работает экспорт.** Starter регистрирует bean `KafkaSpanExporter`. Batch span processor Spring Boot передаёт спаны каждому bean `SpanExporter`, поэтому применяются параметры пакетной обработки и фильтры спанов Boot.

**Producer.** Он идемпотентен с `acks=all` и отделён от любого `KafkaTemplate` приложения. Экспортёр владеет им и закрывает его при завершении работы после отправки последних спанов.

**Переопределение bean-компонентов.** Приложение может определить собственный bean `KafkaSpanExporter`, `SearchableAttributeKeys` или `traceAttributeAdvisor`.

**Согласование версий.** Кодировщиком является внутренний `TraceRequestMarshaler` OpenTelemetry SDK. Используйте версию OpenTelemetry, управляемую той версией Spring Boot, на которой основан starter. Экспортёр кодирует пустой запрос при запуске, поэтому несоответствие версий выявляется сразу, а не повторяется при каждом экспорте.

## Контракт записей

| Часть | Содержимое |
|---|---|
| Topic | `tcs.tracing.topic` (по умолчанию `otlp-traces`) |
| Key | Trace id: 32 строчных hex-символа (строка UTF-8) |
| Value | OTLP/protobuf `ExportTraceServiceRequest` (`opentelemetry/proto/collector/trace/v1`), содержащий спаны **одного** трейса из одного пакета экспорта, сгруппированные по resource, затем по instrumentation scope. Он создаётся собственным кодировщиком OpenTelemetry SDK, поэтому соответствует содержимому, отправляемому OTLP-экспортёром SDK. Байты также разбираются как `TracesData`. |
| Header `tcs-searchable-attribute` | Повторяющийся: один заголовок на каждый индексируемый ключ атрибута, присутствующий в атрибутах спанов записи; значением является ключ в UTF-8. Отсутствует, если индексируемого ключа нет. |

Если спаны одного трейса попадают в разные пакеты экспорта, создаётся несколько записей с одинаковым ключом. Они попадают в одну партицию и сохраняют порядок. OpenTelemetry Collector `kafkareceiver` с `encoding: otlp_proto` может читать такой топик без дополнительных преобразований.

**Индексируемые ключи:**
- ключи аннотаций `@TraceAttribute` с `searchable = true`, значением по умолчанию;
- `tcs.tracing.searchable-attribute-keys`;
- `management.tracing.baggage.tag-fields`, поскольку Micrometer Tracing копирует эти baggage-записи в каждый спан.

TCS индексирует только значения индексируемых ключей. Каждый атрибут всё равно сохраняется со своим спаном.

## `@TraceAttribute` и `@TraceAttributes`

После нормального возврата аннотированного метода каждая аннотация вычисляет SpEL-выражение и устанавливает результат в текущий спан (`Span.current()`, обычно server-спан HTTP).

```java
@TraceAttributes({
        @TraceAttribute(key = "user_id", value = "userId"),                        // свойство возвращаемого значения
        @TraceAttribute(key = "idp.auth_session_id", value = "#sessionId"),        // аргумент по имени
        @TraceAttribute(key = "oauth.authorization_code",
                        value = "T(com.example.Hashes).sha256(authorizationCode)"), // никогда не экспортировать секреты открыто
        @TraceAttribute(key = "otp.attempt", value = "#attempt", searchable = false) // сохраняется, но не индексируется
})
public SecondFactorResult verify(String sessionId, String otp, int attempt) { … }

// та же повторяющаяся форма
@TraceAttribute(key = "user_id", value = "userId")
@TraceAttribute(key = "idp.auth_session_id", value = "#sessionId")
public SecondFactorResult verify(String sessionId, String otp, int attempt) { … }
```

- **Контекст выражения.** Корневой объект — возвращаемое значение. Доступны переменные:
  - `#result`;
  - аргументы по имени (`#sessionId`; Maven parent Spring Boot компилирует с `-parameters`);
  - аргументы по позиции (`#p0`, `#a0`);
  - `#args`.
- **Типизированные значения.**
  - `String`, `boolean`, целые числа (как `long`) и числа с плавающей точкой (как `double`) сохраняют свой тип.
  - Перечисления и любые другие значения преобразуются через `toString()`.
  - Значение `null` ничего не устанавливает.
- **Где может объявляться аннотация.** На методе bean-компонента или на методе интерфейса либо суперкласса, который он реализует. Это должен быть Spring bean, который Spring AOP способен проксировать: самовызов не перехватывается.
- **Ошибки никогда не достигают вызывающей стороны.**
  - Если метод выбрасывает исключение, атрибут не устанавливается, а исключение распространяется без изменений.
  - Если метод возвращает `null` или `void`, выражения по результату пропускаются (журнал DEBUG); выражения по аргументам всё равно применяются.
  - Любая другая ошибка вычисления записывается в журнал WARN с ключом, выражением и методом; остальные атрибуты всё равно устанавливаются.
- **Элемент контейнера — `value`, а не `values`.** Java требует это имя для контейнера повторяемой аннотации.

## Сборка

Модуль является частью реактора TCS v2 и наследует его parent POM (`ru.aasmc:trace-collector`). Из `tcs-v2/`:

```bash
mvn verify -pl otlp-kafka-export-tracing-starter                    # тесты (*Tests, без брокера), Spotless, JaCoCo
mvn install -pl otlp-kafka-export-tracing-starter -am -DskipTests   # в ~/.m2, с parent POM
```
