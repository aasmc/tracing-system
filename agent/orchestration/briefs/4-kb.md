# Задание 4-kb — обновление базы знаний после приёмки фазы 4

## Область работ

После вердикта ACCEPT фазы 4 и финальных исправлений кода обновить только `docs/knowledge-base/index.html`. Следовать `.agents/skills/tcs-knowledge-base/SKILL.md`; где практично, сохранить незатронутые разделы байт-в-байт.

## Исправления содержимого

- **tc-ingester:** заменить запланированные badges Kafka consumer/DLQ/offset-commit/scheduler реальным потоком: batch poll с production concurrency 8 → listener → transactional ingest → DB commit → batch offset acknowledgement; exponential infrastructure retry; 23514 → maintainer ensure → retry; реальный синхронный DLQ с original key/value и reason/exception/source headers. Объяснить SmartLifecycle phase-0 maintenance до polling listener и scheduled create/drop/cleanup/analyze.
- **Метрики:** документировать meters ingest и partition §3.11 и их явную семантику at-least-once processing: считаются только успешно закоммиченные delivery attempts, failed transactional attempts ничего не считают, а намеренный replay считает ещё одну processing attempt, хотя DB writes остаются идемпотентными. Partition-ahead gauge никогда не опускается ниже нуля. Production self-OTLP export выключен.
- **tc-test-infra:** описать расширенные реальные Kafka helpers: produce with headers, committed/end offsets, group reset, стандартное создание topic и ограниченная test support.
- **tc-persistence:** документировать `countEndingBefore` и почему per-table dropped counters считают candidates в той же locked transaction непосредственно перед drop.
- Оставить REST controllers отмеченными «запланировано»; не придумывать поведение фазы 5. Сохранить все предыдущие исправленные контракты (trace-id cursor, `$kvlist`, микросекундные partitions, nullable parent).

## Поставка

- Сохранить однофайловый дизайн с автономной анимацией и поведение accessibility. Обновлять captions/steps/SVG nodes там, где необходимо, а не добавлять только статические описания.
- Дата footer — 3 декабря 2026 и commit placeholder `PHASE4_COMMIT`; оркестратор заменяет его на hash code commit фазы 4 перед отдельным коммитом страницы.
- Проверить в реальном Chromium на ширинах desktop/mobile: autoplay/full loop, visible-only/hidden pauses, reduced motion, anchors, отсутствие JS errors или горизонтального overflow.
- Не изменять Java/design/orchestration files, не создавать commit и не начинать фазу 5.
