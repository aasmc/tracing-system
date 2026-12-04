# Задание 5-kb — обновление базы знаний после приёмки фазы 5

Обновить только `docs/knowledge-base/index.html` согласно проектному навыку knowledge-base. Сохранить работающие разделы/контракты фазы 4 и ранее.

## Содержимое

- Обзор и tc-query-api: REST теперь реален, удалить его badges «запланировано». Показать автоматические анимированные HTTP flows для endpoints trace/span/search/attribute-keys/business-operation через controllers → application services → transactions/repositories → PostgreSQL.
- Документировать точную карту endpoints, cursor только из trace-id, repeated `attr.*` values как AND-ed criteria с dedup дубликатов, RFC 7234 Warning, typed attributes/int-as-string и коды/статусы RFC 9457 ProblemDetail, включая реальный query timeout.
- Поток security: реальные OIDC issuer discovery/JWKS/JWT validation, `SCOPE_tcs.read`, 401/403, публичные health/OpenAPI, GET-only CORS с exposed Warning, ограничение Prometheus CIDR.
- OpenAPI: управляемый springdoc, расширение `x-attr-criteria` для dynamic criteria, общая ProblemDetail schema, фактические error responses/Warning header, канонический resource `tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml` и тесты byte+semantic parity.
- Replica fallback: replica-first validation, cached health через Clock, primary fallback и жизненный цикл pool; не утверждать, что reads всегда используют primary.
- Тестовая инфраструктура: реальные JWTs с/без scope, ранний DynamicPropertySource для Boot auto-config, server-side фильтр роли tc_query, IdP fixture через реальный writer.

## Поставка

Сохранить один самодостаточный русский HTML, современный адаптивный дизайн, автономные visible-only looping flows, hidden/offscreen pauses и статическое состояние reduced-motion. REST больше не должен быть отмечен как запланированный; UI остаётся будущим. Дата footer — 3 декабря 2026 и placeholder `PHASE5_COMMIT`, который оркестратор заменит на hash code commit фазы 5.

Проверить реальный Chromium desktop/mobile: все anchors, включая новые подразделы, autoplay/full loop, offscreen/hidden pause, reduced motion, ноль JS errors и отсутствие горизонтального overflow. Не изменять другие файлы, не создавать commit и не начинать фазу 6.
