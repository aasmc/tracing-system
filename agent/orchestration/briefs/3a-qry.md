# Задание 3a-qry — шаг a фазы 3: application API query-api (пункт плана 3a-2)

## Цель

Модуль `tcs-v2/tc-query-api` получает API прикладного слоя: типы пункта плана 3a-2 с полными контрактами Javadoc на русском, компилирующиеся под `-Werror`. Тела stubs выбрасывают `UnsupportedOperationException` (соглашение шага a плана §0.1). Никаких REST controllers — они фаза 5.

## Область работ

- Модуль: `tcs-v2/tc-query-api`, пакет `ru.aasmc.tracing.collector.query` (sub-packages согласно design).
- Типы: `TraceAssembler`, `AttributeSearch` (+ `SearchCriteria`, `Cursor`), `BusinessOperationService`, `BusinessOperationProperties` (`@ConfigurationProperties` с валидацией definition), `QueryProperties`.
- Вне области работ: REST/DTO/security (фаза 5), реализации сверх stubs, тесты (шаг c).

## Контракты

Прочитать перед написанием:

- `agent/design-v2/03-low-level-design.md` §4 — разделы query: форма `TraceView` (resources, typed attributes, events, links), правила truncation, разбор criteria и clamping с warnings, round trip cursor, limits, error codes (`NO_CRITERIA`, `TOO_MANY_CRITERIA`, unknown definition / foreign key, `QUERY_TIMEOUT`), business-operation definitions и `seenInWindow`.
- `agent/design-v2/06-use-cases.md` — сценарии использования query (UC-05 и search/operation).
- `agent/design-v2/05-domain-model.md` §3–§4 — `TraceSummary`, `BusinessOperationDefinition`, `OperationLinker`, `CorrelationLookup`, `WalkLimits`.
- Порты чтения persistence в `tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/`: `TraceReader`, `AttributeSearchRepository` (две перегрузки — никаких `Optional` parameters), `TraceSummaryRepository`, `AttributeKeyRepository`, `TraceAttributeLinks`.

Ключевая семантика, которую Javadoc должен закрепить: clamping возвращает warning (как представлен — result wrapper? проверить 03 §4), непрозрачность cursor (слой API не должен раскрывать детали SQL keyset), валидация definition при запуске (duplicate names/keys, empty keys → контекст падает), отображение timeout в `QueryTimeoutException`.

## Правила

- `agent/orchestration/CONVENTIONS.md` и `CLAUDE.md` обязательны: русский самодостаточный Javadoc, никаких `Optional` parameters, `-Werror`, Spotless.
- Проверка: `cd tcs-v2 && mvn verify -pl tc-query-api -am` (BUILD SUCCESS, никаких новых тестов).

## Отчёт

Записать `agent/orchestration/reports/3a-qry.md` по шаблону, вернуть дословно. Отметить каждое решение сигнатуры, не закреплённое документами. Ограничение: ~40 строк.
