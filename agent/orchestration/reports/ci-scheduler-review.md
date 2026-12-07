# CI scheduler fix review — APPROVE

Второй fix проверен в фактических файлах и на управляемом порядке классов. Блокирующих замечаний нет. Implementation не изменялось.

## Исправленный invariant соответствует scheduler contract

`SchedulerIT.java:101-112` больше не сравнивает глобальный `max(upper_bound)` общей БД. Вместо этого тест:

- переводит управляемые часы на `2043-06-01T12:00:00Z`;
- ждёт партицию, покрывающую `coveredPoint = advanced + 29 минут`;
- использует прежний bounded Awaitility timeout.

Это прямо проверяет production contract: scheduled tick после смены часов создаёт покрытие до `now + partitionsAhead` (30 минут). Точка `12:29` находится внутри обязательного диапазона, поэтому тест не ослаблен. Первый await на drop/current coverage, счётчики, gauge и role/thread assertions не изменены.

При этом устранена именно подтверждённая причина: `PartitionMaintainerIT.java:32-41` работает с 2041 годом, а его `NOW_ENSURE + 30m` может стать глобальным max и сделать старое ожидание роста max недостижимым для scheduler, работающего около real now.

## Отсутствие ложного PASS и пересечений

- Покрытие `2043-06-01T12:29` появляется только после продвижения часов и scheduled ensure; прямого вызова `runOnce()` в тесте нет.
- Единственный другой найденный fixture с той же календарной датой — `PartitionRepositoryIT.java:280`, но он использует `2043-06-01T00:00:00Z` и не пересекается с целевой точкой.
- 2041 leftovers и real-now retention coverage не могут удовлетворить новую assertion. Таким образом, ложный PASS на чужих партициях исключён по текущему набору fixtures.

## Class orderer и побочные эффекты

`tc-ingester/src/test/resources/junit-platform.properties:1-3` задаёт `ClassOrderer$ClassName` только для тестов модуля `tc-ingester`. Это детерминированно ставит `PartitionMaintainerIT` перед `SchedulerIT` и закрепляет исходный CI interleaving, а не полагается на JVM discovery order.

Изменение не затрагивает production или другие Maven modules и не задаёт порядок методов. Порядок классов делает общий fixture повторяемым; два сообщённых полных verify подтверждают отсутствие проявившегося нежелательного order side effect.

## Фактическая проверка ревью

Отдельно выполнен:

```bash
mvn -pl tc-ingester -am \
  -Dit.test=PartitionMaintainerIT,SchedulerIT \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dfailsafe.failIfNoSpecifiedTests=false \
  -Djacoco.skip=true verify
```

Результат: **BUILD SUCCESS**. Лог подтверждает фактический порядок: сначала `PartitionMaintainerIT` (6 tests), затем `SchedulerIT` (1 test). Всего 7/7 green. `git diff --check` успешен.

Сообщённые два полных verify **363 green** не повторялись. Первый fix (два scheduler workers + различные advisory keys) остаётся в силе; второй fix не подменяет и не ослабляет его contract.
