# 03 — TCS v2: низкоуровневый проект

**Связанные документы:** [02 Высокоуровневый проект](02-high-level-design.md) · [04 Хранение](04-storage-design.md) · [05 Доменная модель](05-domain-model.md) · [06 Варианты использования](06-use-cases.md) · [07 Диаграммы последовательности](07-sequence-diagrams.md)

Содержание:

1. Соглашения
2. `otlp-kafka-export-tracing-starter` v2
3. `tc-ingester`
4. `tc-query-api`
5. `tc-schema-migrator`
6. `tc-ui`
7. Сквозные вопросы: структура Maven, тестирование, сборка

---

## 1. Соглашения

- Java 25, Spring Boot 4.1.3 для TCS (стартер остаётся на версии Boot, которую используют его пользователи, сейчас 4.1.2), Jackson 3 (`tools.jackson.*`).
- Пакеты TCS находятся под `ru.aasmc.tracing.collector.<module>`; стартер остаётся в `ru.aasmc.tracing.starter`.
- JDBC через `JdbcClient` / `NamedParameterJdbcTemplate`; без JPA. Каждый SQL-оператор приведён в 04.
- Каждый размер, количество и временной предел является конфигурационным свойством со значением по умолчанию (без констант в коде или CHECK-ограничений). Фиксированы только внешние форматы: 16-байтовые trace id, 8-байтовые span id, номера полей OTLP.
- Приведённые ниже наброски показывают структуру и важные строки. Это не окончательный код; TDD-план (09) создаёт реальные классы через тесты.

---

## 2. `otlp-kafka-export-tracing-starter` v2

### 2.1 Обязанности

1. Отключать собственный OTLP-экспортёр трейсов Spring Boot и копировать вероятность sampling (без изменений от v1).
2. Экспортировать завершённые спаны в Kafka как OTLP/protobuf, одну запись на трейс, ключ = trace id (**изменено**).
3. Добавлять заголовки `tcs-searchable-attribute` для searchable-ключей, присутствующих в записи (**новое**).
4. Предоставлять `@TraceAttribute` (теперь repeatable) и `@TraceAttributes`, вычисляемые `TraceAttributeInterceptor` (AOP advisor) по возвращаемому значению **и** аргументам метода, устанавливая типизированные значения (**изменено**).

### 2.2 Диаграмма компонентов

```mermaid
flowchart LR
    subgraph app[Application JVM]
        bean[Service bean method<br/>@TraceAttribute / @TraceAttributes]
        aspect[TraceAttributeInterceptor]
        keys[SearchableAttributeKeys]
        span[Span.current&#40;&#41;]
        bsp[BatchSpanProcessor]
        exp[KafkaSpanExporter]
        enc[OtlpTraceRequestEncoder<br/>TraceRequestMarshaler]
        tpl[KafkaTemplate&lt;String, byte&#91;&#93;&gt;<br/>owned by the exporter]
    end
    bean -->|around advice| aspect
    aspect -->|setAttribute typed| span
    aspect -->|add key| keys
    span -->|on end| bsp --> exp
    exp --> enc
    exp -->|contains key?| keys
    exp --> tpl -->|record| kafka[(otlp-traces)]
```

### 2.3 Файлы

| Файл | Статус | Назначение |
|---|---|---|
| `OtlpKafkaTracingEnvironmentListener` | Без изменений (добавлен Javadoc, собственный тестовый класс) | Отключает OTLP-экспортёр Boot, копирует вероятность sampling |
| `OtlpKafkaTracingAutoConfiguration` | Изменён | Стек производителя `byte[]`, bean `SearchableAttributeKeys`, подключение advisor |
| `OtlpKafkaTracingProperties` | Изменён | Добавляет `tracing.searchable-attribute-keys`; сериализатор значения производителя становится `ByteArraySerializer` |
| `KafkaSpanExporter` | Изменён | Кодирует OTLP, добавляет заголовки |
| `OtlpTraceRequestEncoder` | Новый | `Collection<SpanData>` → байты `ExportTraceServiceRequest` |
| `SearchableAttributeKeys` | Новый | Потокобезопасный набор searchable-ключей |
| `TraceAttribute` | Изменён | `@Repeatable(TraceAttributes.class)`, новый элемент `searchable` |
| `TraceAttributes` | Новый | Контейнерная аннотация |
| `TraceAttributeInterceptor` (заменяет `TraceAttributeAspect`) | Изменён | Advisor вместо `@Aspect`; обрабатывает обе аннотации, включая объявленные в интерфейсе, аргументы в SpEL, типизированные значения |
| `TraceMessage`, `TraceMessageMapper` | **Удалены** | Заменены OTLP |

`pom.xml`: добавить `io.opentelemetry:opentelemetry-exporter-otlp-common` (версия управляется OpenTelemetry BOM Boot). Удалить `tools.jackson.core:jackson-databind`, если больше ничто его не использует. Test scope: добавить `io.opentelemetry.proto:opentelemetry-proto` 1.11.1-alpha для декодирования в тестах. Версия артефакта становится `0.1.0-SNAPSHOT`. **Как реализовано:** стартер является модулем `tcs-v2/otlp-kafka-export-tracing-starter` reactor v2 и наследует его parent POM; `aspectjweaver` больше не является зависимостью (перехватчик — обычный Spring AOP advisor).

### 2.4 `OtlpTraceRequestEncoder` и `KafkaSpanExporter`

```java
package ru.aasmc.tracing.starter;

/** Encodes spans as the protobuf form of an OTLP {@code ExportTraceServiceRequest}. */
final class OtlpTraceRequestEncoder {

    private OtlpTraceRequestEncoder() {
    }

    static byte[] encode(Collection<SpanData> spans) {
        TraceRequestMarshaler request = TraceRequestMarshaler.create(spans);   // groups by resource, then scope
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(request.getBinarySerializedSize());
        try {
            request.writeBinaryTo(bytes);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);   // ByteArrayOutputStream never throws; kept for the signature
        }
        return bytes.toByteArray();
    }
}
```

```java
package ru.aasmc.tracing.starter;

/**
 * Exports each batch as one Kafka record per trace. The key is the trace id in lowercase hex, the value is an
 * OTLP/protobuf {@code ExportTraceServiceRequest}, and one {@value #SEARCHABLE_ATTRIBUTE_HEADER} header names each
 * searchable attribute key that occurs in the record's spans.
 */
public class KafkaSpanExporter implements SpanExporter {

    public static final String SEARCHABLE_ATTRIBUTE_HEADER = "tcs-searchable-attribute";

    private final KafkaTemplate<String, byte[]> kafkaTemplate;
    private final String topic;
    private final SearchableAttributeKeys searchableKeys;
    private final AtomicBoolean shutdown = new AtomicBoolean();

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        if (shutdown.get()) {
            return CompletableResultCode.ofFailure();
        }
        Map<String, List<SpanData>> spansByTrace = new LinkedHashMap<>();
        for (SpanData span : spans) {
            spansByTrace.computeIfAbsent(span.getTraceId(), ignored -> new ArrayList<>()).add(span);
        }
        List<CompletableResultCode> results = new ArrayList<>(spansByTrace.size());
        spansByTrace.forEach((traceId, traceSpans) -> results.add(exportTrace(traceId, traceSpans)));
        return CompletableResultCode.ofAll(results);
    }

    private CompletableResultCode exportTrace(String traceId, List<SpanData> spans) {
        try {
            ProducerRecord<String, byte[]> record = new ProducerRecord<>(topic, null, traceId, OtlpTraceRequestEncoder.encode(spans),
                    searchableKeyHeaders(spans));
            CompletableResultCode result = new CompletableResultCode();
            kafkaTemplate.send(record).whenComplete((metadata, exception) -> {
                if (exception == null) {
                    result.succeed();
                } else {
                    log.error("Failed to export trace {} to Kafka topic {}", traceId, topic, exception);
                    result.failExceptionally(exception);
                }
            });
            return result;
        } catch (RuntimeException exception) {
            log.error("Failed to export trace {} to Kafka topic {}", traceId, topic, exception);
            return CompletableResultCode.ofExceptionalFailure(exception);
        }
    }

    private List<Header> searchableKeyHeaders(List<SpanData> spans) {
        Set<String> present = new LinkedHashSet<>();
        for (SpanData span : spans) {
            span.getAttributes().forEach((key, value) -> {
                if (searchableKeys.contains(key.getKey())) {
                    present.add(key.getKey());
                }
            });
        }
        return present.stream()
                .<Header>map(key -> new RecordHeader(SEARCHABLE_ATTRIBUTE_HEADER, key.getBytes(StandardCharsets.UTF_8)))
                .toList();
    }

    // flush() and shutdown() unchanged from v1
}
```

Примечания:

- **Формат ключа.** `SpanData.getTraceId()` уже возвращает 32 шестнадцатеричных символа в нижнем регистре, поэтому ключ равен строке trace id в логах и UI.
- **Почему одна запись на трейс, а не одна на пакет.** Запись на пакет смешивала бы трейсы и не могла бы иметь ключ trace id; записи на трейс сохраняют все фрагменты трейса в одной партиции и упорядоченными (02 ADR-01).
- **Заголовки.** Один повторяющийся заголовок на ключ, поэтому ключи не требуют экранирования. Запись без searchable-ключей не имеет заголовка.
- **Размер записи.** Не более `management.opentelemetry.tracing.export.max-batch-size` (512) спанов Boot на запись; ≈ 230 КБ в худшем случае при размерах A2, ниже значения `max.request.size` по умолчанию 1 МиБ.
- **Защита от внутреннего API.** `OtlpTraceRequestEncoderTests` декодирует байты с помощью `ExportTraceServiceRequest.parseFrom` и сравнивает каждое поле с входным `SpanData`. Обновление Boot, изменяющее `TraceRequestMarshaler`, приводит к сбою этого теста.

### 2.5 `SearchableAttributeKeys`

```java
package ru.aasmc.tracing.starter;

/** The attribute keys whose values the trace backend should index for search. */
public final class SearchableAttributeKeys {

    private final Set<String> keys = ConcurrentHashMap.newKeySet();

    public SearchableAttributeKeys(Collection<String> initialKeys) {
        keys.addAll(initialKeys);
    }

    public void add(String key) {
        keys.add(key);
    }

    public boolean contains(String key) {
        return keys.contains(key);
    }
}
```

Bean начинает работу с:

1. `tcs.tracing.searchable-attribute-keys` (список, по умолчанию пустой), для ключей, задаваемых другим кодом, например `Span.current().setAttribute` или инструментацией;
2. `management.tracing.baggage.tag-fields` (связывается с `Binder`), потому что Micrometer Tracing копирует эти записи baggage в каждый спан. Это рекомендуемый способ переносить `idp.auth_session_id` между сервисами.

`TraceAttributeInterceptor` добавляет каждый устанавливаемый ключ, чья аннотация имеет `searchable = true` (по умолчанию). Ключи в аннотациях — статические строки, поэтому набор остаётся небольшим.

### 2.6 `@TraceAttribute`, `@TraceAttributes` и перехватчик

```java
package ru.aasmc.tracing.starter;

/**
 * Adds an attribute to the current span after the annotated method returns normally. The value is a SpEL
 * expression whose root object is the return value; {@code #result}, the arguments by name ({@code #clientId}),
 * by position ({@code #p0}, {@code #a0}) and {@code #args} are available as variables.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(TraceAttributes.class)
public @interface TraceAttribute {

    String key();

    String value();

    /** Whether the trace backend indexes this attribute so that traces can be found by its value. */
    boolean searchable() default true;
}
```

```java
package ru.aasmc.tracing.starter;

/** Adds several attributes to the current span from one method; holds repeated {@link TraceAttribute}s. */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface TraceAttributes {

    TraceAttribute[] value();
}
```

**Почему элемент называется `value`, а не `values`.** Java принимает контейнер для `@Repeatable`, только если его единственный элемент-массив называется `value` (JLS §9.6.3). С `value` обе формы работают и означают одно и то же:

```java
@TraceAttributes({
        @TraceAttribute(key = "user_id", value = "userId"),
        @TraceAttribute(key = "client_id", value = "#clientId")
})
public FirstFactorResult authenticate(String clientId, Credentials credentials) { … }

// equivalent: the compiler wraps repeated annotations into @TraceAttributes
@TraceAttribute(key = "user_id", value = "userId")
@TraceAttribute(key = "client_id", value = "#clientId")
public FirstFactorResult authenticate(String clientId, Credentials credentials) { … }
```

```java
package ru.aasmc.tracing.starter;

public class TraceAttributeInterceptor implements MethodInterceptor {

    private final Supplier<SearchableAttributeKeys> searchableKeys;   // resolved lazily, see the advisor bean
    private final SpelExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();
    private final Map<AnnotatedElementKey, MethodAttributes> attributesByMethod = new ConcurrentHashMap<>();

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        Object result = invocation.proceed();           // exceptions propagate; no attributes on failure
        Class<?> targetClass = AopUtils.getTargetClass(invocation.getThis());
        MethodAttributes attributes = attributes(invocation.getMethod(), targetClass);
        // parameter names come from the implementation method, which the annotations may not be declared on
        MethodBasedEvaluationContext context = new MethodBasedEvaluationContext(result, attributes.method(), invocation.getArguments(), parameterNames);
        context.setVariable("result", result);
        context.setVariable("args", invocation.getArguments());
        Span span = Span.current();
        for (CompiledAttribute attribute : attributes.compiled()) {
            attribute.applyTo(span, context, result);
        }
        return result;
    }

    private MethodAttributes attributes(Method method, Class<?> targetClass) {
        return attributesByMethod.computeIfAbsent(new AnnotatedElementKey(method, targetClass), ignored -> {
            Method specific = AopUtils.getMostSpecificMethod(method, targetClass);
            // TYPE_HIERARCHY search: also finds annotations declared on interface or superclass methods
            return new MethodAttributes(specific, AnnotatedElementUtils.findMergedRepeatableAnnotations(specific, TraceAttribute.class).stream()
                    .map(annotation -> new CompiledAttribute(annotation, parser.parseExpression(annotation.value())))
                    .toList());
        });
    }

    private record MethodAttributes(Method method, List<CompiledAttribute> compiled) {}

    private record CompiledAttribute(TraceAttribute annotation, Expression expression) {

        void applyTo(Span span, EvaluationContext context, Object result) { … }
    }
}
```

**Отклонение (spike 0-15 фазы 0): advisor, а не `@Aspect`.** Pointcut AspectJ `@annotation(…)` сопоставляет только аннотации на методе реализации; аннотация, объявленная на методе интерфейса, никогда не сопоставляется (проверено с JDK- и CGLIB-прокси). Поэтому перехватчик регистрируется как advisor, чей pointcut проверяет унаследованные аннотации:

```java
ComposablePointcut pointcut = new ComposablePointcut(new AnnotationMatchingPointcut(null, TraceAttribute.class, true))
        .union(new AnnotationMatchingPointcut(null, TraceAttributes.class, true));   // true = check interfaces and superclasses
new DefaultPointcutAdvisor(pointcut, new TraceAttributeInterceptor(searchableKeys));
```

С этим pointcut работают аннотации на методе класса, на методе интерфейса и повторяющаяся форма; разрешаются `#paramName`, `#p0`, `#a0`, `#args` и `#result`. Стартеру больше не нужен AspectJ в classpath.

Правила `CompiledAttribute.applyTo`:

1. Вычислить выражение. Если оно даёт `null`, ничего не устанавливать.
2. Если вычисление выбрасывает исключение и возвращаемое значение равно `null` (например, `userId` при результате `null`), записать в лог на DEBUG и ничего не устанавливать. Любая другая ошибка вычисления записывается в лог на WARN с ключом, выражением и методом. Вызывающей стороне никогда ничего не выбрасывается (контракт без изменений).
3. Установить атрибут с его типом:

   | Значение | Вызов OTel |
   |---|---|
   | `String`, `Enum`, любой другой объект | `setAttribute(key, value.toString())` |
   | `Boolean` | `setAttribute(key, boolean)` |
   | `Long`, `Integer`, `Short`, `Byte` | `setAttribute(key, long)` |
   | `Double`, `Float` | `setAttribute(key, double)` |

4. Если аннотация является `searchable`, добавить ключ в `SearchableAttributeKeys` (до завершения спана, чтобы экспортёр его увидел).

Изменения поведения по сравнению с v1, все совместимы с существующими использованиями:

- Методы, возвращающие `null` или `void`, теперь получают атрибуты из аргументов (v1 полностью пропускал их).
- Числа и логические значения сохраняют свой тип (v1 сохранял каждое значение как строку). Бэкенд индексирует каноническую текстовую форму, поэтому поиск по `42` находит int-атрибут 42 (04 §5.3).
- Атрибут по-прежнему устанавливается на `Span.current()` в момент возврата, то есть на спан, текущий для вызывающей стороны (обычно HTTP server span), а не на новый спан.

**Корреляционные значения, являющиеся секретами.** Для `oauth.authorization_code` IdP должен хешировать значение в выражении, например `value = "T(ru.example.idp.Hashes).sha256(authorizationCode)"` в сервисе второго фактора и `value = "T(ru.example.idp.Hashes).sha256(#request.code)"` в token endpoint. Обе стороны производят одно значение, поэтому связывание продолжает работать, а исходный код никогда не покидает сервис.

### 2.7 Свойства

**Отклонение (ревью фазы S).** Spring Boot 4 объявляет устаревшими `management.otlp.tracing.*` на уровне `error` (замены находятся под `management.tracing.export.otlp.*` и `management.opentelemetry.tracing.export.*`), поэтому стартер перешёл на собственное пространство имён `tcs.tracing`, а его настройки пакетирования удалены в пользу настроек Boot.

| Свойство | По умолчанию | Изменение |
|---|---|---|
| `tcs.tracing.enabled` | `true` | **Переименовано** из `management.otlp.tracing.export.enabled` |
| `tcs.tracing.topic` | `otlp-traces` | **Переименовано** из `management.otlp.topic` |
| `tcs.tracing.kafka.*` | Идемпотентный производитель, `acks=all`, максимум повторов, `max.block.ms=5000` | **Переименовано** из `management.otlp.kafka.*`; сериализаторы фиксированы (`String`/`byte[]`); рекомендуется `compression-type: zstd`. Значение `max.block.ms` по умолчанию не даёт недоступному брокеру блокировать поток экспорта на стандартные для Kafka 60 с на трейс |
| `tcs.tracing.searchable-attribute-keys` | `[]` | **Новое** |
| `management.tracing.sampling.probability` | `1.0`, пока стартер экспортирует (значение Boot по умолчанию 0.1) | Собственное свойство sampling стартера удалено; он задаёт свойство Boot с самым низким приоритетом |
| `management.opentelemetry.tracing.export.schedule-delay` / `timeout` / `max-queue-size` / `max-batch-size` | Boot: 5 с / 30 с / 2048 / 512 | Заменяют `management.otlp.tracing.export.*` |

### 2.8 Автоконфигурация

**Отклонение (ревью фазы S).** Стартер не регистрирует `BatchSpanProcessor`. `OpenTelemetryTracingAutoConfiguration` Boot создаёт собственный процессор (`@ConditionalOnMissingBean`) до обработки автоконфигурации стартера, и этот процессор экспортирует в каждый bean `SpanExporter`. Поэтому стартер только предоставляет экспортёр, а фильтры спанов и пакетирование Boot применяются. Производитель Kafka также не является bean: будучи bean `SmartLifecycle`, Spring останавливал его до того, как tracer provider экспортировал последние спаны. Экспортёр владеет им и закрывает его в `shutdown()` (`ProducerFactory.reset()`).

```java
@Bean
@ConditionalOnMissingBean
public SearchableAttributeKeys searchableAttributeKeys(OtlpKafkaTracingProperties properties, Environment environment) {
    // tcs.tracing.searchable-attribute-keys ∪ management.tracing.baggage.tag-fields
}

@Bean
@ConditionalOnMissingBean
@ConditionalOnBooleanProperty(name = "tcs.tracing.enabled", matchIfMissing = true)
public KafkaSpanExporter kafkaSpanExporter(OtlpKafkaTracingProperties properties, SearchableAttributeKeys keys) {
    DefaultKafkaProducerFactory<String, byte[]> producerFactory = new DefaultKafkaProducerFactory<>(
            properties.getKafka().buildProducerProperties(), new StringSerializer(), new ByteArraySerializer());
    return new KafkaSpanExporter(new KafkaTemplate<>(producerFactory), properties.getTopic(), keys);
}

@Bean
@ConditionalOnMissingBean(name = "traceAttributeAdvisor")
@Role(BeanDefinition.ROLE_INFRASTRUCTURE)   // also applied when Boot falls back to InfrastructureAdvisorAutoProxyCreator (no AspectJ)
public static DefaultPointcutAdvisor traceAttributeAdvisor(ObjectProvider<SearchableAttributeKeys> searchableAttributeKeys) {
    ComposablePointcut pointcut = new ComposablePointcut(new AnnotationMatchingPointcut(null, TraceAttribute.class, true))
            .union(new AnnotationMatchingPointcut(null, TraceAttributes.class, true));
    // the advisor is created while post-processors are set up; resolve the registry once, on the first call
    return new DefaultPointcutAdvisor(pointcut,
            new TraceAttributeInterceptor(SingletonSupplier.of(searchableAttributeKeys::getObject)));
}
```

Дополнительные изменения по ревью:
- **Логирование.** Экспортёр записывает один WARN на неудачный пакет, с количеством неудачных трейсов и наиболее конкретной причиной. Stack trace по трейсам записываются на DEBUG.
- **Быстрый сбой при несоответствии версий.** Экспортёр кодирует пустой запрос в конструкторе, поэтому несоответствующий OpenTelemetry SDK вызывает сбой при запуске. `LinkageError` во время экспорта приводит к сбою этого экспорта, а не к завершению рабочего потока.
- **Неразбираемые выражения.** Перехватчик один раз записывает в лог на WARN выражение, которое не может разобрать, и игнорирует его. Результат метода всегда возвращается.

### 2.9 Тесты стартера

| Тестовый класс | Что доказывает |
|---|---|
| `OtlpTraceRequestEncoderTests` | Байты декодируются как `ExportTraceServiceRequest`; идентификаторы, время, kind, status, атрибуты каждого типа, события, связи, resource и scope соответствуют `SpanData`; спаны двух resource производят два `ResourceSpans` |
| `KafkaSpanExporterTests` | Одна запись на трейс; ключ = trace id; заголовки только для присутствующих searchable-ключей; сбой отправки и частичный сбой приводят к сбою результата с одним предупреждением; shutdown сбрасывает и закрывает производителя один раз |
| `SearchableAttributeKeysTests` | Начальные ключи, добавленные ключи, потокобезопасность |
| `TraceAttributeInterceptorTests` | Одна аннотация; контейнер; повторяющаяся форма; аргументы по имени и позиции; результаты `void` и `null`; типизированные значения; ошибки вычисления и разбора не выбрасываются; `searchable = false` не регистрируется; аннотации, объявленные в интерфейсе |
| `OtlpKafkaTracingAutoConfigurationTests` | Подключение bean; значения производителя по умолчанию; поля baggage tag становятся searchable; пользовательские bean имеют приоритет над автоконфигурацией; с автоконфигурацией tracing Boot процессор Boot передаёт спаны экспортёру |
| `OtlpKafkaTracingEnvironmentListenerTests` | OTLP-экспорт Boot выключен и полный sampling по умолчанию во время экспорта; явные свойства имеют приоритет; ничего при отключённом экспорте |

### 2.10 Изменения демонстрационного приложения

**Отклонение (фаза 7-0).** Независимый `opentelemetry-demo` является parent ровно с тремя исполняемыми сервисами, каждый из которых использует реальный стартер и явный W3C propagator:

- `idp-service` предоставляет `GET /hello` и `POST /demo/login/first-factor`, `/second-factor`, `/token`, владеет ограниченным состоянием login/code и вызывает account/audit;
- `account-service` проверяет синтетические учётные данные/OTP и вызывает audit;
- `audit-service` записывает ограниченные события login/token. T1 first-factor и T2 second-factor следуют IdP → account → audit; T3 token exchange следует IdP → audit. Все нижестоящие вызовы RestClient распространяют текущий W3C trace.

Три запроса верхнего уровня производят три трейса, связанные `idp.auth_session_id` и SHA-256 `oauth.authorization_code`; типизированные `user_id`, `client_id`, `auth.factor` и неиндексируемый `otp.attempt` демонстрируются через аннотации. Исходные учётные данные, коды и токены никогда не становятся атрибутами или сообщениями лога.

Compose-стек корня репозитория запускает начальную загрузку PostgreSQL/Kafka, migrator, ingester, query-api, Keycloak, три бизнес-сервиса, UI и генератор нагрузки business-workflow. Обязательна проверка с реальными Keycloak + Chromium + API/DLQ/сбоем/конечной нагрузкой; MockMvc/MSW не являются доказательством живой работы. README корня и демо содержат фактические команды запуска/отладки/очистки.

---

## 3. `tc-ingester`

### 3.1 Обязанности

- Потреблять `otlp-traces` пакетами, декодировать OTLP, валидировать, отображать на строки.
- Выбирать searchable-атрибуты каждой записи (заголовки ∪ `tcs.indexing.additional-keys`).
- Записывать каждый пакет poll в одной транзакции, идемпотентно; затем фиксировать смещения.
- Публиковать недекодируемые записи в `otlp-traces.dlq`.
- Пропускать записи старше окна retention.
- Заранее создавать партиции и удалять истёкшие (один экземпляр за раз).

### 3.2 Диаграмма компонентов

```mermaid
flowchart TB
    subgraph tc-ingester
        listener[OtlpRecordListener<br/>@KafkaListener batch]
        service[IngestService<br/>@Transactional]
        decoder[OtlpRecordDecoder]
        selector[SearchableKeySelector]
        mapper[IngestBatchBuilder]
        cache[ResourceWriteCache]
        writer[SpanBatchWriter]
        dlq[DeadLetterPublisher]
        maint[PartitionMaintainer<br/>@Scheduled]
        window[RetentionWindow]
    end
    kafka[(otlp-traces)] --> listener --> service
    service --> decoder
    service --> mapper
    mapper --> selector
    mapper --> window
    service --> dlq --> dlqTopic[(otlp-traces.dlq)]
    service --> writer
    writer --> cache
    writer --> pg[(PostgreSQL primary)]
    maint --> pg
    maint --> window
```

### 3.3 Классы

| Пакет `…collector.ingest` | Класс | Роль |
|---|---|---|
| `kafka` | `OtlpRecordListener` | Пакетный слушатель; делегирует `IngestService`; при «no partition» обеспечивает партиции и повторно выбрасывает исключение |
| `kafka` | `DeadLetterPublisher` | Отправляет исходные key/value с заголовками причины, ждёт подтверждения |
| `kafka` | `IngesterKafkaConfiguration` | Фабрика контейнера: batch, `AckMode.BATCH`, обработчик ошибок, concurrency |
| `decode` | `OtlpRecordDecoder` | `byte[]` → `DecodedRecord` или `RejectedRecord(reason)` |
| `write` | `IngestBatchBuilder` | Декодированные записи → `IngestBatch` (строки resource, span, attribute) |
| `write` | `SpanBatchWriter` | Три оператора `INSERT … SELECT FROM unnest(…) ON CONFLICT DO NOTHING` |
| `write` | `ResourceWriteCache` | Запоминает недавно записанные хеши resource, поэтому каждый upsert выполняется не более одного раза за интервал обновления |
| `partition` | `PartitionMaintainer` | Плановые вызовы `ensure` и `drop` под advisory lock |
| — | `IngestService` | Оркестрирует один пакет внутри одной транзакции |
| — | `IngesterProperties` | `tcs.ingest.*`, `tcs.indexing.*`, `tcs.retention.*` |

Используемые доменные типы (05): `TraceId`, `SpanId`, `Span`, `AttributeValue`, `Resource`, `ResourceHash`, `SearchableKeys`, `IndexedValues`, `RetentionWindow`.

### 3.4 Конфигурация Kafka

```yaml
spring:
  kafka:
    bootstrap-servers: ${KAFKA_BOOTSTRAP}
    consumer:
      group-id: tc-ingester
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.ByteArrayDeserializer
      enable-auto-commit: false
      auto-offset-reset: earliest
      max-poll-records: 500
      properties:
        isolation.level: read_committed
        max.poll.interval.ms: 300000
        fetch.min.bytes: 1048576
        fetch.max.wait.ms: 200
    listener:
      type: batch
      ack-mode: batch
      concurrency: 8
management:
  tracing:
    export:
      otlp:
        enabled: false          # no self-tracing (02 ADR-10)
tcs:
  ingest:
    topic: otlp-traces
    dead-letter-topic: otlp-traces.dlq
    dead-letter-send-timeout: 10s
    retry-max-interval: 30s
    future-timestamp-tolerance: 5m
  indexing:
    additional-keys: []
    max-value-length: 256
    max-values-per-span: 64
  retention:
    window: 1h
    partition-width: 10m
    partitions-ahead: 30m
    drop-grace: 1m
    drop-lock-timeout: 2s
    maintenance-interval: 1m
    resource-refresh-interval: 10m
```

Обработчик ошибок: `DefaultErrorHandler` с `ExponentialBackOff(initial 500 ms, multiplier 2, max interval = retry-max-interval)` и неограниченными попытками. Ошибки декодирования никогда до него не доходят (они попадают в DLQ внутри пакета), поэтому он видит только инфраструктурные сбои (PostgreSQL недоступен, сбой публикации DLQ) и повторяет весь пакет до успеха (02 §11.2).

### 3.5 Обработка одного пакета poll

```java
@Transactional
public IngestResult ingest(List<ConsumerRecord<String, byte[]>> records) {
    Instant now = clock.instant();
    List<DecodedRecord> accepted = new ArrayList<>(records.size());
    for (ConsumerRecord<String, byte[]> record : records) {
        Instant receivedAt = Instant.ofEpochMilli(record.timestamp());
        if (retentionWindow.isExpired(receivedAt, now)) {
            expired++;                          // returned in IngestResult, not metered inside the transaction
            continue;
        }
        if (retentionWindow.isTooFarInFuture(receivedAt, now)) {
            deadLetters.publish(record, RejectionReason.FUTURE_TIMESTAMP, null);
            continue;
        }
        switch (decoder.decode(record.value())) {
            case DecodedRecord.Accepted decoded ->
                    accepted.add(decoded.withReceivedAt(receivedAt).withSearchableKeys(searchableKeys(record)));
            case DecodedRecord.Rejected rejected -> deadLetters.publish(record, rejected.reason(), rejected.detail());
        }
    }
    BuiltBatch built = batchBuilder.build(accepted);
    writer.write(built.batch());                // same transaction
    return IngestResult.of(records, built, expired);
}
```

Последовательность: 07 SD-01. Смещения фиксируются контейнером после возврата `ingest`, то есть после фиксации транзакции. Слушатель вызывает `metrics.batchCommitted(result, duration, records)` только после фиксации транзакционным прокси; сам `IngestService` не обращается к meter registry.

### 3.6 Декодирование и валидация (`OtlpRecordDecoder`)

1. `ExportTraceServiceRequest.parseFrom(bytes)`. `InvalidProtocolBufferException` → отклонить `UNDECODABLE`.
2. Для каждого спана:
   - `trace_id` должен быть 16 байт и не полностью нулевым; `span_id` — 8 байт и не полностью нулевым; `parent_span_id` — пустым или 8 байт → иначе отклонить `INVALID_ID`.
   - `end_time_unix_nano ≥ start_time_unix_nano` → иначе отклонить `INVALID_TIME`.
3. Запрос с нулём спанов принимается и ничего не записывает.
4. Вся запись отклоняется, если любой спан недопустим. Частичное принятие сделало бы повторную обработку DLQ неоднозначной.

Ключу записи не доверяют; идентификаторы берутся из полезной нагрузки. Ключ, отличающийся от trace id спанов, только увеличивает `tcs.ingest.key.mismatch`.

### 3.7 Построение строк (`IngestBatchBuilder`)

Для каждого `ResourceSpans`:

- `Resource` → `ResourceRow(hash, attributesJson, schemaUrl, receivedAt)`. Хеш — первые 8 байт SHA-256 от protobuf-байтов сообщения `Resource`, за которыми следует schema URL, прочитанные как знаковый `long` (02 ADR-11). `service.name` читается из его атрибутов (по умолчанию `unknown_service`).
- Для каждого `ScopeSpans` и `Span` → `SpanRow`: received_at, trace_id (`uuid`), span_id (`long`), parent_span_id (`Long` или null), trace_state, flags, name, kind, start/end nanos, status code и message, service name, resource hash, scope name/version/attributes, attributes/events/links как JSON (04 §5.2), dropped counts.
- Для каждого атрибута спана, чей ключ является searchable, → `AttributeRow` через `IndexedValues.of(value, maxValueLength)` (05 §3.4): строки как есть, логические `true`/`false`, целые в десятичном виде, double в кратчайшей форме Java, массивы — одна строка на скалярный элемент. Значения длиннее `max-value-length` не индексируются (`tcs.ingest.attributes.too.long`). Не более `max-values-per-span` строк на спан.

Строки дедуплицируются внутри пакета (один и тот же спан или resource дважды в одном poll) перед записью. `ON CONFLICT DO NOTHING` терпел бы такие дубликаты, но upsert resource использует `ON CONFLICT DO UPDATE`, который приводит к сбою оператора, затрагивающего одну строку дважды (SQLSTATE `21000`).

### 3.8 `SpanBatchWriter`

Три оператора на пакет, в этом порядке, все в транзакции пакета (SQL в 04 §6):

1. Upsert `resource` для хешей, которые `ResourceWriteCache` не считает свежими;
2. Вставка `span` из массивов `unnest`;
3. Вставка `trace_attribute` из массивов `unnest`.

`unnest` с одним массивом на столбец отправляет пакет из 500 записей (≈ 3 000 спанов) как один оператор на таблицу. Бенчмарк (04 §10) сравнивает это с `COPY` во временную таблицу; переключаться, только если `COPY` явно быстрее на пике.

`ResourceWriteCache` — `ConcurrentHashMap<Long, Instant>` от хеша к последнему записанному `last_seen_at`. Хеш записывается снова, когда новейший `received_at` пакета для него более чем на `resource-refresh-interval` позже кэшированного значения. Сравнение использует время записи, а не настенные часы, поэтому потребитель, догоняющий многочасовое отставание, по-прежнему обновляет `last_seen_at` по мере продвижения времени записей, на что опирается правило очистки (04 §7.3). Запись в кэше сохраняется только после фиксации транзакции (`TransactionSynchronization.afterCommit`), поэтому откаченный пакет никогда не оставляет кэшированный хеш без строки.

### 3.9 Публикация dead-letter

```java
void publish(ConsumerRecord<String, byte[]> record, RejectionReason reason, String detail) {
    ProducerRecord<String, byte[]> deadLetter = new ProducerRecord<>(deadLetterTopic, null, record.key(), record.value(), List.of(
            header("tcs-dlq-reason", reason.name()),
            header("tcs-dlq-exception", detail == null ? "" : detail),
            header("tcs-dlq-source-partition", Integer.toString(record.partition())),
            header("tcs-dlq-source-offset", Long.toString(record.offset()))));
    deadLetterTemplate.send(deadLetter).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
}
```

Отправка синхронна, поэтому сбой DLQ приводит к сбою пакета (повторяется), а не к потере poison-записи. Повторная доставка после более позднего сбоя базы данных может опубликовать одну poison-запись дважды; потребители DLQ должны терпеть дубликаты.

### 3.10 `PartitionMaintainer`

```java
@Scheduled(fixedDelayString = "${tcs.retention.maintenance-interval}",
           initialDelayString = "${tcs.retention.maintenance-interval}")
public void maintain() {
    Instant now = clock.instant();
    // each step commits on its own: the drop holds ACCESS EXCLUSIVE on both parents until its commit
    underLock(() -> partitions.ensure(window.expiryBoundary(now), window.coverUntil(now), window.partitionWidth()));
    int dropped = underLock(() -> partitions.dropEndingBefore(window.dropBoundary(now), config.dropLockTimeout()));   // min(now − window − grace, expiry boundary)
    // per-table counters increment only after the drop transaction commits
    if (dropped > 0) {
        underLock(() -> {
            partitions.deleteResourcesLastSeenBefore(window.dropBoundary(now).minus(config.resourceRefreshInterval()));
            partitions.analyzeTables();                           // tc.analyze_data_tables(): parents and partitions
            return 0;
        });
    }
    // tcs.partitions.ahead reads coveredUntil() live at scrape and clamps exhausted coverage to zero
}

private int underLock(IntSupplier step) {                       // 0 when another instance holds the lock
    return transactionTemplate.execute(status -> partitions.tryLock() ? step.getAsInt() : 0);   // pg_try_advisory_xact_lock
}
```

- Выполняется на каждом экземпляре инжестора; advisory lock позволяет одному из них выполнять работу.
- `config` содержит собственные настройки `tcs.retention.*` maintainer (`dropLockTimeout`, `resourceRefreshInterval`); они не входят в `RetentionWindow`.
- **Отклонение (spike 0-13, 0-16 фазы 0).** Drop удерживает `ACCESS EXCLUSIVE` на обоих родителях до фиксации своей транзакции, и установленный им `lock_timeout` действует до этого момента, поэтому три шага фиксируются отдельно (каждый снова берёт advisory lock). Resource удаляются только после успешного drop, поэтому drop, истёкший по времени, никогда не оставляет живые спаны без их resource. `tc_ingester` не может выполнять `ANALYZE` таблиц (PostgreSQL только предупреждает и пропускает их; `MAINTAIN` на родителях не охватывает партиции), поэтому `analyzeTables()` вызывает функцию `SECURITY DEFINER` `tc.analyze_data_tables()` (04 §4.2), которая также анализирует каждую партицию. Это важно, потому что auto-analyze отключён вместе с autovacuum.
- Он также выполняется один раз при запуске в фазе 0 `SmartLifecycle`, до запуска контейнеров слушателей в их более поздней фазе по умолчанию, поэтому новая база данных получает партиции до первого poll. Сбой обслуживания прерывает обновление контекста и предотвращает запуск слушателя. Начальная задержка планировщика равна интервалу обслуживания, потому что lifecycle bean владеет немедленным запуском.
- `OtlpRecordListener` перехватывает SQLSTATE `23514` («no partition of relation … found for row»), вызывает `ensure` через тот же шаг `underLock` и повторно выбрасывает исключение, чтобы пакет повторился. Параллельные вызовы `ensure` из нескольких pod иначе конкурировали бы за одно имя партиции. Spring отображает `23514` на `DataIntegrityViolationException`, как любое другое состояние `23xxx`, поэтому слушатель проверяет SQLSTATE причины, а не тип исключения (spike 0-14).
- **Отклонение (фаза 3, завершено в фазе 4).** Maintainer предоставляет `boolean runOnce()` (true, когда этот экземпляр удерживал advisory lock и работал) вместо наброска `maintain()`; фаза 4 добавляет подключение `@Scheduled`, lifecycle запуска и метрики из §3.11. Метод кэша из §3.8 — `recordOnCommit(map)`: он сам регистрирует синхронизацию after-commit и завершается сбоем вне транзакции.

- `dropEndingBefore` использует `RetentionWindow.dropBoundary`: `now − window − dropGrace`, ограниченное границей истечения, чтобы партиция, созданная с более ранней шириной, чей конец может не попадать на текущую сетку, никогда не удалялась, пока ещё принимает записи. `RetentionWindow.isExpired` отклоняет записи старше начала партиции, содержащей `now − window`, поэтому каждая партиция, которая может быть удалена, заканчивается на границе истечения или раньше, и вставка никогда не конкурирует с drop (04 §7.2, 05 §3.5).

### 3.11 Метрики

| Метрика | Тип | Теги |
|---|---|---|
| `tcs.ingest.records` | Counter | `outcome` = accepted, expired, dead_letter |
| `tcs.ingest.spans`, `tcs.ingest.attributes` | Counter | — |
| `tcs.ingest.attributes.too.long` | Counter | — |
| `tcs.ingest.key.mismatch` | Counter | — |
| `tcs.ingest.batch.duration` | Timer | — |
| `tcs.ingest.batch.size` | Distribution | — |
| `tcs.partitions.ahead` | Gauge (секунды покрытия после now) | — |
| `tcs.partitions.dropped` | Counter | `table` |

- **Отклонение (ревью фазы 4).** Счётчики приёма и таймер/сводка пакета измеряют успешно зафиксированные попытки доставки — семантику обработки at-least-once, — а не уникальные вставленные строки: повторное воспроизведение после сброса группы потребителей повторно учитывает пакет, а неудачная транзакционная попытка ничего не учитывает (слушатель записывает метрики только после возврата транзакционного вызова). Таблица квитанций доставки не вводится.

---

## 4. `tc-query-api`

### 4.1 Обязанности

- Трейс по id, спан по id, поиск по атрибутам, ключи атрибутов.
- Определения бизнес-операций и поиск операций.
- Валидация JWT (scope `tcs.read`), ошибки ProblemDetail, OpenAPI.

### 4.2 Диаграмма компонентов

```mermaid
flowchart TB
    subgraph tc-query-api
        tc[TraceController]
        sc[SearchController]
        bc[BusinessOperationController]
        assembler[TraceAssembler]
        search[AttributeSearch]
        summaries[TraceSummaries]
        linker[OperationLinker<br/>domain]
        links[TraceAttributeLinks<br/>persistence]
        defs[BusinessOperationDefinitions<br/>@ConfigurationProperties]
        reader[TraceReader]
    end
    tc --> assembler --> reader
    sc --> search --> summaries
    bc --> linker --> links
    bc --> defs
    bc --> summaries
    reader --> pg[(replica)]
    search --> pg
    links --> pg
    summaries --> pg
```

### 4.3 Эндпоинты

| Метод | Путь | Вариант использования | Ответ |
|---|---|---|---|
| GET | `/api/v2/traces/{traceId}` | UC-05 | `TraceView` или 404 |
| GET | `/api/v2/spans/{spanId}` | UC-06 | `SpanMatches` (0…n) |
| GET | `/api/v2/traces?attr.{key}={value}&…&from=&to=&limit=&cursor=` | UC-07 | `TraceSearchPage` |
| GET | `/api/v2/attribute-keys` | UC-08 | `["auth.factor","client_id",…]` |
| GET | `/api/v2/business-operation-definitions` | UC-09 | `[BusinessOperationDefinitionView]` |
| GET | `/api/v2/business-operations/{definition}?key=&value=` | UC-09 | `BusinessOperationView` |
| GET | `/api/v2/traces/{traceId}/business-operations` | UC-10 | `[BusinessOperationView]` (по одному на определение, в котором участвует трейс) |

Идентификаторы в путях — шестнадцатеричные в нижнем или верхнем регистре (32 / 16 символов). Недопустимые → `400 INVALID_TRACE_ID` / `INVALID_SPAN_ID`.

### 4.4 DTO

```java
public record TraceView(
        String traceId,
        TraceSummaryView summary,
        List<SpanView> spans,                 // ordered by start time
        Map<String, ResourceView> resources,  // by resource hash (hex), referenced from spans
        boolean truncated) {                  // more than tcs.query.max-spans-per-trace spans
}

public record TraceSummaryView(
        String traceId, String rootServiceName, String rootSpanName, boolean rootSpanFound,
        Instant start, Duration duration, int spanCount, int errorCount, List<String> serviceNames) {
}

public record SpanView(
        String spanId, String parentSpanId, String name, String kind, String serviceName,
        Instant start, long durationNanos, String statusCode, String statusMessage,
        List<AttributeView> attributes, List<EventView> events, List<LinkView> links,
        String resource, ScopeView scope, Instant receivedAt) {
}

public record AttributeView(String key, String type, Object value) {   // type: string|bool|int|double|array|kvlist|bytes
}                                                                      // int values are strings (JavaScript precision)

public record SpanMatches(String spanId, List<SpanMatch> matches) {
    public record SpanMatch(String traceId, String spanName, String serviceName, Instant start) {
    }
}

public record TraceSearchPage(List<TraceSummaryView> traces, String nextCursor) {
}

public record BusinessOperationView(
        String definition,
        List<String> primaryValues,           // values of the definition's first key in the operation
        Instant start, Instant end,
        boolean hasErrors,
        boolean truncated,                    // a walk limit was hit
        List<OperationTraceView> traces) {    // ordered by start
    public record OperationTraceView(TraceSummaryView summary, List<LinkingValue> linkingValues) {
    }
    public record LinkingValue(String key, String value, String spanId) {
    }
}
```

**Отклонение (фаза 3).** Небольшие уточнения из реализации прикладного слоя:
- `AttributeView.type` получает `empty` для значения OTLP без установленного поля (хранится как JSON `null`, 04 §5.2). `NaN` и бесконечные double хранятся как JSON-строки, поэтому читаются обратно с типом `string`.
- Statement timeout из §4.10 применяется к каждой транзакции чтения с `set_config('statement_timeout', …, true)`, параметризованной формой `SET LOCAL`; SQLSTATE `57014` отображается на `QueryTimeoutException`.
- Ограничению `from` нужно окно retention на стороне запроса; оно связывает настройку `tcs.retention.window` инжестора.
- `BusinessOperationView.start`/`end` равны `null`, когда ни один сохранённый трейс не принадлежит операции (UC-09 отвечает 200 с пустыми `traces`).
- Допустимый диапазон `from`/`to`, полностью лежащий до окна retention, не является ошибкой клиента (§4.7 фиксирует только ограничение `from`): он даёт пустую страницу с предупреждением об ограничении; `INVALID_TIME_RANGE` зарезервирован для входных данных, которые клиент действительно инвертировал (явный `from` не раньше явного `to`).

### 4.5 Трейс по id (`TraceAssembler`)

1. Разобрать trace id (`TraceId.parse`).
2. `TraceReader.spans(traceId, limit = max-spans-per-trace + 1)` (04 §8.1): один запрос по всем партициям с соединением с `resource`.
3. Пусто → 404 `TRACE_NOT_FOUND` с detail «not found within the retention window of 1 h».
4. Построить сводку с `TraceSummary.of(spans)` (05 §4.1): root = самый ранний спан без родителя; если его нет (частичный трейс), самый ранний спан и `rootSpanFound = false`.
5. Отобразить JSON-столбцы на `AttributeView`, сохранять resource один раз на хеш.

### 4.6 Спан по id

`TraceReader.tracesContainingSpan(spanId)` (04 §8.2) возвращает не более `max-span-matches` (по умолчанию 10) строк. UI открывает единственное совпадение напрямую или перечисляет несколько (64-разрядные span id могут повторяться между трейсами, хотя редко).

### 4.7 Поиск по атрибутам (`AttributeSearch`)

Разбор запроса:

- Каждый параметр запроса с именем `attr.<key>` является критерием `(key, value)`; требуется хотя бы один (`400 NO_CRITERIA`), не более `max-criteria` (по умолчанию 8).
- `from` / `to` (ISO-8601) необязательны; по умолчанию — всё окно. `from` раньше окна ограничивается и сообщается в заголовке ответа `Warning`.
- `limit` по умолчанию 20, максимум `max-page-size` (по умолчанию 100).
- `cursor` — непрозрачный base64url trace id последней строки предыдущей страницы.

Выполнение (SQL в 04 §8.3):

1. Найти трейсы, имеющие **все** критерии: один проход `trace_attribute` по `(key, value)` на критерий, сгруппированный по трейсу с `HAVING count(DISTINCT (key, value)) = :criteria`.
2. Упорядочить по `trace_id DESC`, применить cursor (`trace_id < :cursor`), `LIMIT limit + 1`, чтобы знать, есть ли следующая страница.

**Отклонение (ревью фазы 3).** Ключом сортировки является только trace id, а не начало самого раннего совпадающего спана: агрегаты совпадающих спанов изменяются при поздно поступающих спанах, что перемещало трейсы через cursor и дублировало или теряло их между страницами. Порядок id стабилен, поэтому поздний спан не может переместить уже совпадающий трейс через cursor и продублировать его на более поздней странице.
3. Загрузить сводки для страницы одним сгруппированным запросом по `span` (04 §8.4).

Неселективный критерий (например, только `auth.factor=SMS`) проходит много записей индекса; statement timeout (`tcs.query.statement-timeout`, 5 с) ограничивает его, а UI рекомендует добавить второй критерий.

### 4.8 Ключи атрибутов

Skip scan по индексу `(key, value, …)` с рекурсивным CTE (04 §8.5). Кэшируется на `attribute-keys-cache-ttl` (по умолчанию 30 с).

### 4.9 Бизнес-операции

#### 4.9.1 Конфигурация

```yaml
tcs:
  business-operations:
    max-traces: 200          # per operation
    max-rounds: 8            # breadth-first rounds
    definitions:
      - name: idp.login
        description: One end-user login at the IdP — password, second factor, code-to-token exchange
        keys:                # the first key is the primary key
          - idp.auth_session_id
          - oauth.authorization_code
```

Связывается с `BusinessOperationProperties` (`@Validated`): имена уникальны и непусты, каждое определение имеет хотя бы один ключ, ключи уникальны внутри определения. Недопустимая конфигурация вызывает сбой запуска. Каждый ключ также должен быть searchable на стороне производителя (02 ADR-05); эндпоинт определений отмечает ключи, не встреченные в окне (`seenInWindow = false`), чтобы сделать неправильную конфигурацию видимой.

#### 4.9.2 Обход

`OperationLinker` — доменный сервис (05 §4.3) с портом:

```java
public interface CorrelationLookup {

    /** Traces carrying any of the given key values. */
    Set<TraceId> tracesWith(Collection<KeyValue> values, int limit);

    /** The given keys' values on the given traces. */
    List<Correlation> valuesOf(Collection<TraceId> traces, Collection<String> keys);
}
```

```text
link(definition, start):                      start = a trace id, or a (key, value) of the definition
    knownTraces = {}             correlations = []
    newValues   = start is a value ? {start value} : {}     (rejected unless its key is one of the definition's)
    knownValues = newValues
    if start is a trace:                                     not a round
        found = lookup.valuesOf({start trace}, definition.keys)
        correlations += found;  newValues = knownValues = values(found)
        if newValues not empty: knownTraces = {start trace}   a start trace without the definition's values is not part of the operation
    for round in 1..maxRounds:
        if newValues not empty:
            newTraces = lookup.tracesWith(newValues, maxTraces + 1) − knownTraces
        overLimit = |knownTraces| + |newTraces| > maxTraces
        if overLimit: newTraces = the (maxTraces − |knownTraces|) smallest ids of newTraces
        if newTraces empty: return (knownTraces, correlations, truncated = overLimit)
        knownTraces ∪= newTraces
        found = lookup.valuesOf(newTraces, definition.keys)
        correlations += found
        newValues = values(found) − knownValues;  knownValues ∪= newValues;  newTraces = {}
        if overLimit or newValues empty: return (knownTraces, correlations, truncated = overLimit)
    return (knownTraces, correlations, truncated = true)          rounds exhausted with values left to follow
```

**Отклонение (фаза 1).** По сравнению с первым наброском: начальное значение считается известным, поэтому раунд 2 не запрашивает его снова; корреляции накапливаются за все раунды (набросок возвращал только последний раунд); на пределе трейсов обход сохраняет наименьшие новые id и всё равно загружает их значения, поэтому срез детерминирован и каждый возвращённый трейс имеет свои связывающие значения.

- `tracesWith` → запрос 1 из 04 §8.6; `valuesOf` → запрос 2.
- Пример IdP из `as-777` занимает два раунда: `as-777` → {T1, T2}, чьи значения добавляют код; код → {T3}, который не добавляет нового значения.
- Порядок поступления не имеет значения: какой бы из T2 и T3 ни поступил первым, обход во время запроса видит оба.
- `primaryValues` = distinct-значения первого ключа определения; обычно одно.

#### 4.9.3 Операции трейса

`GET /traces/{traceId}/business-operations` выполняет обход для каждого определения, начиная с трейса, и возвращает те, у которых более нуля связывающих значений. При нескольких определениях это несколько запросов.

### 4.10 Тайм-ауты, соединения, кэширование

| Параметр | По умолчанию |
|---|---|
| `tcs.query.statement-timeout` | 5 с (задаётся на транзакцию с `SET LOCAL statement_timeout`) |
| `tcs.query.max-spans-per-trace` | 10 000 |
| `tcs.query.max-span-matches` | 10 |
| `tcs.query.max-criteria` / `max-page-size` | 8 / 100 |
| `tcs.query.clock-skew-allowance` | 1 мин (используется при отображении `from` на нижнюю границу `received_at`) |
| Datasource | Реплика чтения; `tcs.query.fallback-datasource` = primary, используется при сбое health check реплики |
| Hikari | `maximum-pool-size` 10 на pod |

Тайм-ауты операторов отображаются на `503 QUERY_TIMEOUT` с подсказкой.

### 4.11 Ошибки

RFC 9457 `ProblemDetail` со свойством `code`:

| HTTP | `code` | Когда |
|---|---|---|
| 400 | `INVALID_TRACE_ID`, `INVALID_SPAN_ID` | Неправильный hex или длина |
| 400 | `NO_CRITERIA`, `TOO_MANY_CRITERIA`, `INVALID_TIME_RANGE`, `INVALID_CURSOR` | Параметры поиска |
| 400 | `KEY_NOT_IN_DEFINITION` | Поиск операции с чужим ключом |
| 404 | `TRACE_NOT_FOUND`, `UNKNOWN_DEFINITION` | — |
| 401 / 403 | — | Токен отсутствует / отсутствует `tcs.read` |
| 503 | `QUERY_TIMEOUT` | Statement timeout |

### 4.12 Безопасность

```yaml
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: ${OIDC_ISSUER}
tcs:
  security:
    required-scope: tcs.read
    cors-allowed-origins: [https://tcs.example.org]
```

`SecurityFilterChain`: каждый `/api/**` требует `SCOPE_tcs.read`; `/actuator/health/**` общедоступен; `/actuator/prometheus` ограничен сетью кластера.

### 4.13 OpenAPI

springdoc генерирует `/v3/api-docs`; UI генерирует из него свой клиент при сборке (§6.4).

**Отклонение (фаза 5).** Как реализовано:
- §4.10: маршрутизация replica/primary — `ReplicaFirstDataSource` за `tcs.query.fallback-datasource.url`; пул реплики связывает `spring.datasource.hikari.*`, пул primary — `tcs.query.fallback-datasource.hikari.*`, а маршрутизатор является `@Primary` `DataSource`. Health check реплики (проверка соединения) кэшируется на `tcs.query.fallback-health-cache-ttl` (по умолчанию 5 с). Statement timeout применяется к каждой транзакции чтения с `set_config('statement_timeout', …, true)` (параметризованный `SET LOCAL`).
- §4.12: ограничение prometheus использует `tcs.security.prometheus-allowed-cidrs` (список CIDR; пустой запрещает всем, развёртывание задаёт сети кластера); эндпоинт предоставляется через `management.endpoints.web.exposure.include: health,prometheus` с `micrometer-registry-prometheus`. CORS разрешает GET с заголовками `Authorization`/`Content-Type` из `tcs.security.cors-allowed-origins` и предоставляет заголовок `Warning`, чтобы кросс-доменные клиенты видели смягчения поиска; неразрешённый origin отклоняется CORS-фильтром с 403.
- §4.13: то, что springdoc не может вывести из кода, добавляется `OpenApiCustomizer`: расширение `x-attr-criteria` на `GET /traces` (префикс `attr.`, схема строкового значения, хотя бы один критерий, повторное значение параметра является отдельным AND-критерием, точные дубликаты учитываются один раз), общая схема `ProblemDetail` со свойством `code`, фактические ответы 400/404/503 на операцию и заголовок ответа `Warning` на поиске. Документ фиксирует относительный URL сервера `/` (сгенерированный содержал бы случайный порт) и сохраняется побайтово в `tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml`; тест завершается сбоем при любом расхождении.
- Критерии поиска поступают как повторяющиеся параметры запроса `attr.<key>=<value>`; каждое значение каждого параметра становится критерием (значения одного ключа объединяются AND по спанам трейса).
- Ответы ProblemDetail содержат `title` = код и `detail` = сообщение исключения.

---

## 5. `tc-schema-migrator`

Роль не изменилась с v1: приложение Spring Boot с Liquibase, которое запускается как Kubernetes Job перед каждым rollout, подключается как `tc_migrator` (член `tc_owner`) и завершается.

- Changelog в модуле `tc-schema-changelog` (04 §4). Поскольку v1 никогда не развёртывался, changelog v1 заменяются, а не мигрируются.
- После changelog он один раз вызывает `tc.ensure_partitions(now − window, now + ahead, width)`, чтобы первый запуск инжестора не конкурировал на пустой схеме.
- Роли (`tc_owner`, `tc_migrator`, `tc_ingester`, `tc_query`) создаются инфраструктурным кодом; changelog только выдаёт grants (04 §12).

---

## 6. `tc-ui`

### 6.1 Стек

React 19, TypeScript 5, Vite, React Router, TanStack Query, `oidc-client-ts` (Authorization Code + PKCE), `openapi-typescript` + `openapi-fetch` для сгенерированного клиента. Компонентный фреймворк не требуется; небольшой набор стилизованных компонентов сохраняет bundle небольшим.

### 6.2 Маршруты

| Маршрут | Страница | API |
|---|---|---|
| `/` | Поиск: trace id, span id или строки атрибутов (автодополнение ключа + значение), необязательный временной диапазон | `GET /traces/{id}`, `GET /spans/{id}`, `GET /traces?attr…`, `GET /attribute-keys` |
| `/traces/:traceId?span=:spanId` | Представление трейса: сводка заголовка, waterfall, drawer сведений о спане (атрибуты, события, связи, resource), chips «Бизнес-операции» | `GET /traces/{id}`, `GET /traces/{id}/business-operations` |
| `/operations/:definition?key=&value=` | Временная шкала бизнес-операции: трейсы как полосы на общей оси времени, связывающие значения на трейс, отметки ошибок, баннер усечения | `GET /business-operations/{definition}` |

### 6.3 Дерево компонентов

```text
App
├─ AuthProvider (oidc-client-ts)
├─ QueryClientProvider
└─ Router
   ├─ SearchPage
   │  ├─ IdSearchBox            (detects 32 vs 16 hex characters)
   │  ├─ AttributeCriteriaForm  (rows of KeySelect + ValueInput)
   │  └─ TraceResultsTable      (keyset "Load more")
   ├─ TracePage
   │  ├─ TraceHeader
   │  ├─ BusinessOperationChips
   │  ├─ Waterfall              (virtualised rows, depth from parentSpanId)
   │  └─ SpanDetailsDrawer
   └─ OperationPage
      ├─ OperationHeader        (definition, primary values, duration, errors, truncated)
      └─ OperationTimeline      (one bar per trace, linking values as tags)
```

### 6.4 Сборка и доставка

`npm run generate-api` (из документа OpenAPI query API, сохранённого в репозитории), `npm run build`, образ nginx, обслуживающий `dist/` с `try_files … /index.html`. Конфигурация (базовый URL API, OIDC issuer, client id) внедряется при запуске контейнера в `/config.json`.

---

## 7. Сквозные вопросы

### 7.1 Структура Maven (TCS reactor)

```text
trace-collector (pom)
├─ tc-domain             plain Java 25: ids, attributes, spans, summaries, retention window, searchable keys, operation linker
├─ tc-schema-changelog   Liquibase changelogs (resources only)
├─ tc-persistence        JDBC adapters: SpanBatchWriter, PartitionRepository, TraceReader, AttributeSearchRepository, TraceAttributeLinks
├─ tc-test-infra         Testcontainers PostgreSQL 18.7 + Kafka 4.2.2, WireMock (OIDC JWKS), test clock, probes
├─ tc-schema-migrator    Liquibase job
├─ tc-ingester           Kafka adapter, OTLP decoding (opentelemetry-proto), partition maintainer
└─ tc-query-api          REST adapter, security, OpenAPI
tc-ui                    npm project (not a Maven module)
```

Удалённые модули v1: `tc-enricher`, `tc-control-plane`, `tc-maintenance`, `tc-kafka-support`. Декодер OTLP находится в `tc-ingester`, потому что `protobuf-java` больше ничему не нужен.

Правило зависимостей (ArchUnit): `tc-domain` не зависит ни от чего, кроме JDK; `tc-persistence` зависит от `tc-domain`; сервисы зависят от обоих; ни один сервис не зависит от другого сервиса.

### 7.2 Стратегия тестирования

Правила v1 (v1 09 §0.3) сохраняются:

- `tc-domain`: обычные JUnit `*Test`, без Spring.
- Всё остальное: полноконтекстные `@SpringBootTest` с именем `*IT`, PostgreSQL и Kafka только через Testcontainers, внешний HTTP только через WireMock, без `@MockitoBean`.
- Стартер сохраняет собственные более лёгкие тесты (брокер не нужен), плюс один контрактный тест на Testcontainers с Kafka в фазе E2E.

Пирамида тестов по модулю и порядок TDD приведены в 09.

### 7.3 Сборка и выполнение

- `mvn verify` запускает surefire, failsafe, Spotless (Palantir) и JaCoCo; компилятор использует `-Werror`.
- OCI-образы с `spring-boot:build-image`; флаги JVM `-XX:MaxRAMPercentage=75`.
- Виртуальные потоки включены для query API (`spring.threads.virtual.enabled=true`); потоки слушателя инжестора — платформенные потоки, управляемые контейнером.
