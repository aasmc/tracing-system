# CI scheduler fix review — APPROVE

Блокирующих замечаний нет. Implementation не изменялось.

## Проверка исправления

- `tc-ingester/src/main/resources/application.yaml:4-10` задаёт `spring.task.scheduling.pool.size=2`, поэтому partition и important scheduled jobs не делят один worker.
- `ImportantTraceMaintenance.java:25-30,83-86` использует собственный key `0x7463_696d_706f_7274` (`tcimport`). Он отличается от partition key `0x7463_7061_7274_6974` в `JdbcPartitionRepository.java:21-24`. Operation projector использует отдельное двухкомпонентное `pg_try_advisory_xact_lock(namespace, definition)` lock space и не создаёт пересечения.
- `PartitionRepository.tryLock()` сохранён. `JdbcPartitionRepository.java:46-58` делегирует его прежнему ключу, а новый overload использует тот же transaction-scoped SQL и nullable-safe Boolean handling. Оба реальных implementors/обёртки учитывают новый метод; существующие callers не меняются.
- Важная сериализация important maintenance между экземплярами сохранена общим `LOCK_KEY`, но она больше не сериализует important и partition maintenance друг с другом.

## Regression

`SchedulerIT.java:117-124` проверяет наличие как минимум двух различных `scheduling-*` workers через фактические записи `AsyncRoleProbe`. Тест по-прежнему проходит через реальный scheduled path, а не прямой вызов maintenance. На прежнем однопоточном pool такая assertion упала бы; она корректно фиксирует именно pool regression. Новый overload также записывается в `IngesterTestConfiguration.java:91-95`, поэтому important maintenance попадает в probe.

Разделение ключей дополнительно очевидно из различных констант; данный тест не имитирует их одновременное удержание, но статического расхождения ключей и transaction-scoped semantics достаточно для этого узкого исправления.

## Проверка

Отдельно запущен `SchedulerIT`: **BUILD SUCCESS**, 1/1 test, 0 failures/errors/skips. `git diff --check` успешен. Сообщённый full ingester verify **363 green** не повторялся.

### Неблокирующее замечание

Class Javadoc `ImportantTraceMaintenance.java:13-17` всё ещё говорит «под той же advisory-блокировкой, что и обслуживание партиций», хотя код теперь использует собственный ключ. Стоит убрать это устаревшее предложение при следующем затрагивании файла; на корректность CI fix это не влияет.
