# Задание 3d-ing — шаг d фазы 3 (сторона ingester): реализации, A-01…A-07 зелёные

## Цель

`OtlpRecordDecoder`, `IngestBatchBuilder`, `ResourceWriteCache`, `IngestService` и `PartitionMaintainer` реализованы; все 20 тестов ingester проходят; stubs удалены.

## Область работ

- Реализовать тела stubs в `tcs-v2/tc-ingester` (пакеты `decode`, `write`, `partition`) против ваших красных тестов A-01…A-07 — они являются контрактом; не ослаблять assertions. Если тест противоречит 03 §3, вместо этого сообщить.
- Декодирование использует OTLP protobuf (`opentelemetry-proto`, уже зависимость через test model — при необходимости повысить до main scope); валидация по вашему контракту `RejectionReason`; timestamps явно усекаются до микросекунд (spike 0-12: PgJDBC округляет).
- `IngestService` остаётся `@Transactional`; публикация DLQ происходит внутри batch flow по A-05 (сбой DLQ проваливает batch до коммита любой записи).
- `ResourceWriteCache.recordOnCommit` — синхронизация транзакции согласно вашему изменению API 3c.
- `PartitionMaintainer.runOnce` — advisory lock через `PartitionRepository.tryLock` внутри транзакции, ensure/drop/cleanup в отдельных транзакциях по его Javadoc (семантика 03 §3.10); scheduling — фаза 4, не добавлять.
- **Метрики — фаза 4** — сейчас никакой wiring MeterRegistry; counts находятся в `IngestResult`.
- **Coverage gate**: добавить execution `jacoco:check` (line 0.85 / branch 0.75, фаза verify) в `tc-ingester/pom.xml` как в tc-persistence/tc-query-api.
- **Документы**: любой контракт, отличающийся от 03 §3, получает примечание «Отклонение (фаза 3)» в документе + строку в отчёте. Отметить ваши два отмеченных изменения API (`recordOnCommit`, добавление `PartitionMaintainer`) — проверить, показывает ли 03 §3 старые формы, и если да, обновить примечаниями отклонений.

## Правила

- `CONVENTIONS.md`, `CLAUDE.md` (русский, самодостаточный Javadoc). `mvn spotless:apply`.
- Проверка: `cd tcs-v2 && mvn verify -pl tc-ingester -am` зелёный, включая coverage gate. Другой агент может параллельно запускать сборки в tc-query-api; игнорировать временные сбои там, никогда не изменять этот модуль.

## Отчёт

Записать `agent/orchestration/reports/3d-ing.md` по шаблону, вернуть дословно. Включить показатели coverage. Ограничение: ~50 строк.
