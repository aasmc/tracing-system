# CI fix — SchedulerIT starvation by important-trace maintenance

**Status:** DONE (fix verified: SchedulerIT stable, full `-pl tc-ingester -am` verify green)

## Симптом

В GitHub CI на A3+ падал `tc-ingester SchedulerIT.given_shortInterval_when_clockAdvances_then_scheduledRunCreatesAndDrops`: второй await (рост `coveredUntil` после продвижения часов) истекал за 30 с. Локально тест проходил 10/10 — сбой был средовым (медленная CI-БД, накопленные данные).

## Подтверждённая причина (thread/lock evidence)

1. **Однопоточный планировщик.** В логах все `@Scheduled`-тики идут на потоке `scheduling-1` — Spring Boot по умолчанию даёт пул из одного потока (`spring.task.scheduling.pool.size=1`). `PartitionMaintenanceScheduler` и добавленный в A3 `ImportantTraceMaintenanceScheduler` делили этот единственный поток.
2. **Общая advisory-блокировка.** `ImportantTraceMaintenance` использовал тот же ключ `pg_advisory_xact_lock`, что и обслуживание партиций (`0x7463_7061_7274_6974L` — «tcpartit»), причём держал его на весь `backfill.runChunk` (все отстающие правила за один тик).
3. **Механизм голодания.** На тике после продвижения часов backfill важных трейсов выполнял догоняющее копирование (candidate-запросы + полное копирование спанов/атрибутов/ресурсов по накопленным данным). На медленной CI-БД этот тик удерживал единственный поток планировщика и общую блокировку дольше 28 с, поэтому тик партиций не успевал создать партиции, и `coveredUntil` не рос. Локально догон быстрый, поэтому 10/10 проходило.

## Исправление (минимальное, без ослабления теста/таймаута)

- `application.yaml`: `spring.task.scheduling.pool.size: 2` — обслуживание партиций и важных трейсов работают на разных потоках пула; долгий backfill больше не блокирует тики партиций на общем потоке.
- `PartitionRepository.tryLock(long lockKey)` (новый метод; `tryLock()` делегирует на прежний ключ партиций) и собственный ключ `ImportantTraceMaintenance.LOCK_KEY = 0x7463_696d_706f_7274L` («tcimport») — important-обслуживание сериализуется само с собой между экземплярами, но больше не удерживает блокировку партиций: тик партиций получает свою блокировку независимо от длительности backfill. Декоратор `roleObservingPartitionRepository` в тестовой конфигурации реализует новый метод.

Поведение партиционного обслуживания, семантика блокировок между экземплярами и таймауты тестов не изменены.

Дополнительно (по замечанию ревью): класс-Javadoc `ImportantTraceMaintenance` приведён в соответствие с кодом — он описывает собственный advisory-ключ (`LOCK_KEY`) и отделение от блокировки партиций, а не прежнюю общую блокировку.

## Регрессия

- В `SchedulerIT` добавлен ассерт: `roleProbe` (записывает поток каждого `tryLock`) содержит тики с **двух разных** потоков `scheduling-*` — доказывает `pool.size=2`; при пуле из одного потока ассерт падает.
- Вариант регрессии с внешним удержанием important-блокировки (`pg_advisory_xact_lock`) был опробован и отклонён: он провоцировал постороннюю борьбу двух partition-maintenance (m07, замороженный на 2000-01-01, против drop другого контекста за те же партиции 2000 года) — это отдельная особенность изоляции тестов, не имеющая отношения к исправляемой причине. Подробности ниже.

## Проверки

- `mvn spotless:apply` чисто.
- `SchedulerIT` — зелёный с новым ассертом (9.8 с); до фикса — 10/10 локально (сбой только в CI), после фикса — 5/5 дополнительных прогонов.
- `cd tcs-v2 && mvn -pl tc-ingester -am verify` — **BUILD SUCCESS, 363 теста, 0 падений** (tc-domain 173; tc-test-infra 12; tc-persistence 60; starter 38; tc-ingester 80 = 62 IT + 18 unit), все JaCoCo-гейты пройдены.

## Побочное наблюдение (вне объёма исправления)

При прогоне `SchedulerIT` и отдельного теста изоляции с внешним удержанием important-блокировки обнаружилась борьба двух partition-maintenance: контекст `SchedulerIT` после `@AfterEach` замораживает часы на 2000-01-01, его `ensure` пересоздаёт партиции 2000 года, а `drop` следующего контекста их удаляет — оба удерживают общую блокировку партиций, и тик партиций второго контекста голодает. Это особенность заморозки часов в `SchedulerIT`, проявляющаяся только при последующем контексте, продвигающем часы вперёд; к исправляемой причине CI-сбоя отношения не имеет и здесь не исправлялась.

## Затронутые файлы

- `tcs-v2/tc-ingester/src/main/resources/application.yaml` — `spring.task.scheduling.pool.size: 2`.
- `tcs-v2/tc-persistence/.../PartitionRepository.java`, `JdbcPartitionRepository.java` — `tryLock(long lockKey)`.
- `tcs-v2/tc-ingester/.../important/ImportantTraceMaintenance.java` — собственный `LOCK_KEY`.
- `tcs-v2/tc-ingester/.../IngesterTestConfiguration.java` — декоратор реализует `tryLock(long)`.
- `tcs-v2/tc-ingester/.../SchedulerIT.java` — ассерт двух потоков планировщика.

Незакоммиченные A9-изменения (demo/verifier/UI scripts) не затронуты. Коммита нет.
