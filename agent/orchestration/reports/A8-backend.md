# A8 backend contract — DONE

Добавлен авторитетный top-level `BusinessOperationView.important`; UI-файлы не изменялись.

## Семантика

`BusinessOperationServiceImpl` вычисляет признак по фактически доступным routed summaries и `ImportantTraceMetadataRepository.unexpired(...)`: `important=true`, только если хотя бы один доступный member является живым important trace. Признак не выводится из query или `partial`.

- ordinary operation: `important=false`;
- important non-partial operation: `important=true`, `partial=false`;
- important operation после удаления части ordinary members: `important=true`, `partial=true`;
- после последнего important expiry: `important=false` до projector cleanup, даже если ordinary summary ещё доступна;
- после удаления последней ordinary summary сохраняется текущий empty-view contract: HTTP 200, `important=false`, пустой `traces`; нового 404 не добавлено.

`partial`, `dataAsOf`, существующие paths и detail semantics сохранены.

## Файлы

- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/BusinessOperationView.java`
- `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/BusinessOperationServiceImpl.java`
- `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/BusinessOperationImportanceIT.java`
- `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/BusinessOperationServiceIT.java`
- `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/BusinessOperationControllerIT.java`
- `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/OpenApiIT.java`
- `tcs-v2/tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml`
- `agent/orchestration/reports/A8-backend.md`

## Проверки

Targeted:

```bash
mvn -pl tc-query-api -am -Dtest=BusinessOperationImportanceIT,BusinessOperationServiceIT,BusinessOperationControllerIT -Dsurefire.failIfNoSpecifiedTests=false test
```

Результат: **14/14 green**. Canonical YAML регенерирован штатным runtime `/v3/api-docs.yaml`; временный `OpenApiDumpIT` удалён. `OpenApiIT` дополнительно фиксирует non-nullable `BusinessOperationView.important`.

Финальный прогон:

```bash
mvn spotless:apply
mvn -pl tc-query-api -am verify
```

**BUILD SUCCESS**, 49.157 s; все 6 модулей, Spotless и JaCoCo gates прошли. Domain 173, test-infra 12 IT, persistence 2 architecture + 58 IT, query-api 120 IT; везде 0 failures/errors/skips.

UI остаётся для отдельного агента. A7 не начинался. Коммит не создавался.
