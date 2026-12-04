# Задание 5ab — шаги a+b фазы 5: REST API, security, OpenAPI и тестовая модель

## Цель

Создать API/wiring REST-адаптера и его тестовую модель согласно плану 5a-1/5b-1. Никакого пакета тестов R-01…R-09 и никакого production step-d behaviour сверх необходимого для согласованной endpoint/security/API wiring.

## Область работ

1. **Зависимости:** использовать уже управляемый `springdoc-openapi-starter-webmvc-api` (`${springdoc.version}`) и управляемые Boot security/OAuth2 resource-server starters. Не придумывать версии и не добавлять unmanaged library.
2. **Endpoints/DTOs:** controller mappings под `/api/v2` точно как design 03 §4.3, по возможности переиспользуя существующие application services и DTO/view records. Покрыть trace/span/search/attribute-keys/business-operation definitions/operation-by-value/operations-of-trace. Сохранить cursor, warnings, nullable fields и typed attribute JSON.
3. **Ошибки:** RFC 9457 `ProblemDetail` со свойством `code` из design и стабильным HTTP mapping для каждого кода 03 §4.11, включая query timeout. Invalid path ids должны становиться `INVALID_TRACE_ID`/`INVALID_SPAN_ID`, а не общим 500.
4. **Security:** JWT resource server, использующий существующую issuer/WireMock infrastructure; каждый `/api/**` требует `SCOPE_tcs.read`; health публичен; настраиваемые CORS origins; не ослаблять authentication для тестов. Сохранить ограничения actuator/prometheus согласно design.
5. **OpenAPI:** springdoc `/v3/api-docs` плюс закоммиченный канонический OpenAPI document для `/api/v2` в понятном module resource path. R-08 позже докажет runtime/document parity, поэтому учитывать generation/determinism.
6. **Replica fallback API:** проверить текущую datasource wiring и ввести только routing/health abstraction, необходимую для R-09; не запускать незаметно все reads на primary.
7. **Тестовая модель:** переиспользовать/расширить существующий `TestJwtIssuer` для tokens с и без `tcs.read` (не дублировать issuer logic). Добавить переиспользуемый seeded IdP fixture через реальный writer фазы 2 с явной обработкой partitions/roles. Существующие full-context tests должны по-прежнему загружаться.

## Контракты и правила

- Перед редактированием прочитать design 03 §4.3–§4.13, 06 UC-05…UC-10 и существующие query services/DTOs.
- Русские comments/Javadoc/DisplayName; constructor injection; text blocks; Optional return-only; только named JDBC; никаких новых plain `*Test` вне принятых исключений.
- Не добавлять R-tests, не ослаблять контракты application-service и не начинать UI/фазу 6.
- Оставить неизменённым несвязанный код фазы 4.

## Проверка/отчёт

- `mvn spotless:apply`; `cd tcs-v2 && mvn verify -pl tc-query-api -am` — существующие reactor contexts/tests зелёные под `-Werror` и coverage gates.
- Записать `agent/orchestration/reports/5ab.md` по шаблону: files, расположение OpenAPI resource, решения security/datasource, точная проверка и оставшаяся работа R. Вернуть дословно. Не создавать commit и не обновлять базу знаний.
