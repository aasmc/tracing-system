# Независимое ревью A3 — APPROVE

Финальная точечная проверка после acceptor REJECT подтверждает устранение **A3-EXP-01** без обнаруженных регрессий. Ранее принятые исправления пяти findings сохранены. Implementation не изменялся.

## A3-EXP-01 — expiry нового match после ordinary drop

- `ImportantTraceWriter.java:18-28` теперь возвращает для уже важных неистёкших трейсов их сохранённое `first_received_at`.
- `JdbcImportantTraceWriter.java:24-27,171-184` выполняет один запрос по `uuid[]` с условием `expires_at > :now` и читает `trace_id, first_received_at` из registry. Empty input обрабатывается без запроса; nullable scalar здесь не используется.
- `ImportantTraceIngest.java:60-82`:
  - включает ключи возвращённой map в `copySet`, сохраняя копирование поздних спанов;
  - получает live ordinary stats для last receipt/error aggregation;
  - для уже важного трейса подставляет сохранённый first receipt через `alreadyImportant.getOrDefault(...)`;
  - именно этот first receipt передаёт в `rule.retention().expiresAt(firstReceivedAt)` для каждого нового match.

Это закрывает сценарий, когда ранняя ordinary row уже удалена и live `MIN(received_at)` относится только к позднему спану. Для существующего registry последующий writer по-прежнему использует `LEAST(first_received_at)`, `GREATEST(last_received_at)` и OR для error latch; replay не двигает срок без реально вставленного match.

### Regression ordinary drop → new rule → late span

`ImportantTraceIngestIT.java:466-520` действительно воспроизводит требуемый сценарий:

1. Создаёт важный трейс и дожидается registry.
2. Запускает partition maintenance и проверяет отсутствие ordinary span при сохранении important copy.
3. Создаёт второе правило и отправляет поздний совпадающий спан.
4. Проверяет два rule matches, неизменный исходный `first_received_at` и expiry ровно `storedFirst + новый retention`, а не expiry от позднего спана.

Старые regressions первого позднего совпадения с ранним ERROR и нового правила на старом важном трейсе также остаются в `ImportantTraceIngestIT.java:372-462`.

## Изоляция ImportantRetentionIT

`ImportantRetentionIT.java:38-49` теперь использует собственные:
- topic `otlp-traces-a3c`;
- consumer group `tc-ingester-a3c`;
- статическое создание этого topic перед запуском listener.

Таким образом offset assertions и потребление retention fixtures не разделяются с default `otlp-traces`/`tc-ingester` другими тестами. Управляемые часы и проверки ordinary drop, сохранности перед expiry и каскадного удаления ровно в expiry сохранены.

## Состояние предыдущих пяти findings

- Full-trace stats для первого позднего совпадения: `ImportantTraceIngest.java:65-82`.
- Backfill state только после commit: `ImportantBackfill.java:65-77,85-140`.
- Versioned cursor/reset: `ImportantBackfill.java:43-44,86-90,110-143`.
- Double-read revision с retry/fail-safe: `ImportantRulesCache.java:38-65`.
- Expiry-before/equal real PostgreSQL test: `ImportantRetentionIT.java:132-176`.

Kafka initialization side effect из предыдущего accept остаётся безопасным: standard topics создаются идемпотентно, singleton recursion отсутствует, auto-create unknown topics по-прежнему запрещён.

## Фактические проверки

Выполнены только два относящихся к последнему исправлению IT:

```bash
mvn -pl tc-ingester -am \
  '-Dit.test=ImportantTraceIngestIT#given_ordinaryDroppedAndNewRuleMatchesLateSpan_then_expiryFromStoredFirstReceipt,ImportantRetentionIT' \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dfailsafe.failIfNoSpecifiedTests=false verify
```

Результат: **BUILD SUCCESS**, 2 целевых IT, 0 failures/errors/skips. `git diff --check 9ee124c` успешен. Полный suite не повторялся; сообщённые 347 tests green соответствуют добавлению одного нового regression к предыдущим 346.
