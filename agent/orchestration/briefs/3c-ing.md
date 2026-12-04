# Задание 3c-ing — шаг c фазы 3 (сторона ingester): красные тесты A-01…A-07

## Цель

Тесты приложения ingester A-01…A-07 существуют, компилируются и **падают по правильной причине** (stub `UnsupportedOperationException`, никогда не ошибка компиляции или случайно проходящая assertion).

## Область работ

- Модуль: `tcs-v2/tc-ingester`, классы `*IT`, full-context через новую meta-annotation `@IngesterIT` (повторить `@PersistenceIT`; JDBC adapters происходят из tc-persistence — выполнять их component-scan как `PersistenceAdaptersTestConfiguration` или переиспользовать эту configuration, если она экспортирована; writes выполняются как `tc_ingester` через `TestRoles`/`RoleSwitchingDataSource`, теперь в tc-test-infra).
- Тесты (план §5.3, колонка поведения является контрактом):
  - **A-01 `OtlpRecordDecoderIT`** — golden records (`IdpOtlpRecords`) декодируются со всеми полями; каждая запись `InvalidRecords.all()` отклоняется с ожидаемым `RejectionReason`; пустой request принимается.
  - **A-02 `IngestBatchBuilderIT`** — индексируются только header ∪ configured keys; ограничения value-length и per-span; resource hash и service name; dedup внутри batch.
  - **A-03 `IngestServiceIT`** — batch записей IdP становится rows (проверить через `JdbcProbe`); expired records пропускаются и считаются; future records идут в DLQ.
  - **A-04 `IngestServiceIT`** — poison record попадает в DLQ со своими headers, остальное записывается.
  - **A-05 `IngestServiceIT`** — DLQ unavailable → весь batch падает и ничего не записывается.
  - **A-06 `ResourceWriteCacheIT`** — обновление определяется record time; запись регистрируется только после commit (откатить транзакцию → resource записывается снова в следующий раз).
  - **A-07 `PartitionMaintainerIT`** — один запуск создаёт и удаляет partitions под управлением `MutableClock` (tc-test-infra); из двух параллельных запусков ровно один работает (advisory lock); lock timeout оставляет состояние неизменным.
- `PartitionMaintainer` не входил в 3a-1: добавить его API сейчас (по 03 §3.10: семантика `runOnce()`, lock, ensure+drop+cleanup в отдельных транзакциях, настройки `tcs.retention.*`) как stub и отметить добавление в отчёте.
- DLQ без broker (реальная Kafka принадлежит фазе 4): зарегистрировать recording `DeadLetterPublisher` test fixture bean (написанный вручную, T5 запрещает `@MockitoBean`); для A-05 fixture, который выбрасывает исключение. Per-class properties для limits/timeouts.
- Stubs для сервисов 3a-ing, чтобы контекст запускался; отметить для удаления на шаге d.
- Вне области работ: реализации (шаг d), Kafka listener/scheduler (фаза 4).

## Контракты

- `agent/design-v2/09-implementation-plan.md` §5.3; `agent/design-v2/03-low-level-design.md` §3 (семантика decode/batch/cache/DLQ, поведение maintainer); ваши API 3a-ing и test model 3b-ing.
- T1–T13: уникальные данные на тест (T8 — container общий и переиспользуемый), partitions только через `TestPartitions`/`PartitionMaintainer` (T10), `given_when_then`, обычный `@DisplayName`.

## Правила

- `CONVENTIONS.md`, `CLAUDE.md` (русские comments). `mvn spotless:apply`.
- Проверка: `cd tcs-v2 && mvn verify -pl tc-ingester -am` — ожидается BUILD FAILURE от красных тестов; причины красного состояния по классам в отчёте.

## Отчёт

Записать `agent/orchestration/reports/3c-ing.md` по шаблону, вернуть дословно. Ограничение: ~50 строк.
