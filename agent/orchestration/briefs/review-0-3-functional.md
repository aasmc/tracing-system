# Функциональные исправления после независимого ревью фаз 0–3

## Цель

Исправить каждое замечание в `agent/orchestration/reports/review-0-3-independent.md` с регрессионными тестами. Никакой работы фазы 4. Сохранить уже присутствующие в рабочем дереве параллельные исправления соглашений.

## Необходимые изменения

1. **Тайм-ауты ниже разрешения PostgreSQL 1 ms.** Отклонять `tcs.query.statement-timeout` и `tcs.retention.drop-lock-timeout`, когда они положительны, но `toMillis() < 1`; нулевые/отрицательные значения остаются недопустимыми. Добавить startup-binding tests для `500us` в query properties и ingester properties (ApplicationContextRunner допустим для startup failure). Обычные значения 1 ms+ остаются допустимыми.
2. **Ширина partitions в микросекундах.** И в `JdbcPartitionRepository`, и в `SchemaMigratorApplication` преобразовывать положительный `Duration` в секунды как `getSeconds() + getNano() / 1_000_000_000.0`; никогда не использовать `toMillis()` для этих интервалов. В `tc.ensure_partitions` включать шестизначные микросекунды (`US`) в timestamp имени partition, чтобы точки субсекундной сетки не могли конфликтовать. Обновить hard-coded имена test partitions до фактического соглашения. Добавить реальное интеграционное покрытие ширин `500ms` и `1500us`, проверяя точные границы и успешный идемпотентный повторный запуск. Покрыть запуск migrator с крошечными window/ahead и шириной `500ms`, чтобы тест создавал лишь несколько partitions.
3. **Стабильная pagination при поздних spans.** Заменить изменяемый порядок keyset `(min(start_time), trace_id)` неизменяемым `trace_id DESC`. `SearchCursor` и application `Cursor` содержат только `TraceId`; кодирование cursor — base64url из 32-hex trace id. Удалить теперь неиспользуемый `matchedAt` из `TraceMatch` и SQL, а не сохранять мёртвые данные. `FIRST_PAGE` сортирует по `trace_id DESC`; `NEXT_PAGE` использует `trace_id < :cursorTraceId` и тот же порядок. Добавить тест, который возвращает A на первой странице, вставляет новый более ранний соответствующий span A, затем читает вторую страницу и доказывает отсутствие A и присутствие B; также покрыть поздний span, изменяющий потенциальный aggregate ещё не возвращённой трассы. Обновить `03-low-level-design.md`, `04-storage-design.md`, `06-use-cases.md`, `07-sequence-diagrams.md` кратким отклонением: стабильный порядок id намеренен, потому что aggregates соответствующих spans изменяются при поздних поступлениях.
4. **Tracing никогда не должен ломать бизнес-метод.** В `TraceAttributeInterceptor.CompiledAttribute.applyTo` включить вычисление SpEL, typed conversion/`toString()` и регистрацию searchable-key в защищённый путь. Логировать сбой и продолжать остальные attributes. Добавить тест с возвращаемым объектом, чей `toString()` выбрасывает исключение; проверить возврат исходного результата и применение более позднего attribute.
5. **Однозначные вложенные значения.** Сохранить top-level attribute maps обычными JSON objects. Кодировать каждый `KeyValueListValue` как `{"$kvlist":{...}}`; сохранить bytes как `{"$bytes":"<base64>"}`. Обновить `AttributeViews` для рекурсивного декодирования обоих tags в arrays и nested maps. Пользовательский kvlist с единственным ключом `$bytes` или `$kvlist` должен выполнять round-trip как kvlist, никогда bytes или случайно развёрнутое значение. Добавить round-trip tests для этих случаев и обновить существующие ожидания JSON/документы storage.
6. **Переполнение limit.** Требовать `maxSpansPerTrace < Integer.MAX_VALUE` и `maxPageSize < Integer.MAX_VALUE` в `QueryProperties`; добавить binding tests для отклоняемой границы и допустимого контрольного `Integer.MAX_VALUE - 1`. Существующий `limit + 1` тогда остаётся безопасным.

## Дополнительная очистка прерванного пакета соглашений

- `JdbcProbe` сейчас содержит недавно написанные английские Javadoc/comments: перевести их на русский. `spanCount()` не должен неявно выполнять unbox nullable `queryForObject`; использовать `Objects.requireNonNull` с английским сообщением.
- Проверить все новые изменённые файлы на русские comments/Javadoc, text blocks, constructor injection и named parameters. Не ослаблять тесты для их прохождения.

## Проверка

- Написать и запустить каждый regression test красным до соответствующей реализации; кратко зафиксировать причину красного состояния.
- Запустить отдельные module tests, `mvn spotless:apply`, затем полный `cd tcs-v2 && mvn verify` со всеми coverage gates.
- Обновить `agent/orchestration/reports/review-0-3.md` разделом функциональных исправлений, точным результатом тестов и нерешёнными пунктами. Вернуть отчёт дословно. Не создавать commit.
