# Задание 3a-ing — шаг a фазы 3: application API ingester (пункт плана 3a-1)

## Цель

Модуль `tcs-v2/tc-ingester` получает API прикладного слоя: типы пункта плана 3a-1 с полными контрактами Javadoc на русском, компилирующиеся под `-Werror`. Реализации являются stubs, выбрасывающими `UnsupportedOperationException`, где типу нужно тело (соглашение шага a плана §0.1). Никаких Kafka listener, никакого scheduler — они фаза 4.

## Область работ

- Модуль: `tcs-v2/tc-ingester`, пакет `ru.aasmc.tracing.collector.ingester` (sub-packages согласно design).
- Типы: `OtlpRecordDecoder`, `IngestBatchBuilder` (прикладной уровень: декодированный OTLP → `IngestBatch` tc-persistence; отметить конфликт имени с builder тестовой модели persistence — одинаковое имя является выбором плана, пакет другой), `ResourceWriteCache`, `IngestService`, `DeadLetterPublisher` (интерфейс), `IngesterProperties` (`@ConfigurationProperties`).
- Вне области работ: Kafka configuration/listener (фаза 4), реализации сверх stubs, тесты (шаг c).

## Контракты

Прочитать перед написанием:

- `agent/design-v2/03-low-level-design.md` §3 — разделы ingester: поток record, ошибки decode, выбор searchable-key (header ∪ configured), ограничения value/per-span, хеширование resource и семантика write cache, поведение DLQ, обработка expired/future record, properties.
- `agent/design-v2/06-use-cases.md` — сценарии использования ingest (UC-01… где применимо).
- Порты persistence, которые вы уже знаете (`SpanBatchWriter`, `PartitionRepository`, `IngestBatch`, row records) — вы их создали.
- Типы domain из tc-domain (`Span`, `Attributes`, `IndexedValues`, `RetentionWindow`, `ResourceHash`).

Ключевая семантика, которую Javadoc должен закрепить (из 03 §3): что происходит с unparsable record (DLQ с reason headers), с record старше retention window (skip + count), с future record за пределами tolerance (DLQ), когда DLQ unavailable (весь batch падает, ничего не записано), запись cache entry только после commit.

## Правила

- `agent/orchestration/CONVENTIONS.md` и `CLAUDE.md` обязательны: русский самодостаточный Javadoc, никаких ссылок на design/plan, `NamedParameterJdbcTemplate`, если появится JDBC (здесь его быть не должно), `-Werror`, Spotless.
- Проверка: `cd tcs-v2 && mvn verify -pl tc-ingester -am` (BUILD SUCCESS, никаких новых тестов).

## Отчёт

Записать `agent/orchestration/reports/3a-ing.md` по шаблону, вернуть дословно. Отметить каждое решение сигнатуры, не закреплённое документами. Ограничение: ~40 строк.
