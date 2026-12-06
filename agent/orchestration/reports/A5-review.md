# Независимое ревью A5 — APPROVE

**A5-REBUILD-01 устранён.** Открытых замечаний не осталось. Implementation не изменялся.

## Initial/fingerprint rebuild объединяет все живые IDs

`JdbcOperationWorkRequestRepository.java:67-83` теперь выполняет requeue из:

```sql
SELECT trace_id FROM tc.span
UNION
SELECT trace_id FROM tc.important_trace WHERE expires_at > :now
```

Это одновременно:
- включает ordinary rows, ещё находящиеся в живых партициях;
- включает important-only IDs после ordinary expiry;
- исключает expired important IDs;
- дедуплицирует как повторные spans одного трейса, так и ordinary+important пересечение через `UNION`, поэтому прежняя `ON CONFLICT` cardinality violation не возвращается.

`OperationProjector.java:134-148` вызывает тот же `requeueLiveTraces(now)` и при отсутствии checkpoint (initial/new definition), и после `resetProjection` при смене fingerprint. Одинаковый источник живых IDs исключает расхождение двух rebuild paths.

## Regression с completed queue cleanup

`OperationProjectorIT.java:243-277` подтверждает полный сценарий:

1. Строит и маркирует important операцию.
2. Удаляет ordinary rows.
3. Сдвигает часы и через обычный `projector.runOnce()` удаляет completed queue row; assertion подтверждает отсутствие queue row при сохранении available operation.
4. Меняет fingerprint checkpoint и снова вызывает projector.
5. Проверяет восстановленный important member, `important=true` и linking value из important storage.

Таким образом rebuild больше не зависит от queue row, уже удалённой retention cleanup, и не теряет important-only операцию.

## Итоговое состояние A5

Сохранены ранее принятые свойства: pending queue независим от commit order/received_at, публикация всех late spans/errors и important classification, CAS/rollback semantics, отдельная post-commit queue cleanup, merge/UUID/replay/primary values/truncation, partial/dataAsOf, routed reads, права, metrics и OpenAPI.

## Фактическая проверка

Отдельно запущен только `OperationProjectorIT#fingerprintRebuildRestoresImportantOnlyOperation`: **BUILD SUCCESS**, 1 IT, 0 failures/errors/skips. `git diff --check 357972c` успешен.

Сообщённый full combined verify с **111 query-api IT green** согласуется с новым regression. Полный suite повторно не запускался.
