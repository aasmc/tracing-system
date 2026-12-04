# Задание 7-acceptance — приёмка live demo фазы 7-0

Проверить полное требование пользователя по фактическому коду и live-доказательствам после независимого ревью APPROVE. Прочитать отчёты `7-demo-ab`, `7-demo-c`, `7-propagation`, `7-load`, `7-infra`, `7-live`, review/rereview, README и финальные проверки оркестратора.

## Необходимые доказательства приёмки

1. Ровно три независимо запускаемых бизнес-сервиса с реальным starter, межсервисными вызовами, дополнительными типизированными annotations, W3C propagation, тремя коррелированными трассами на `idp.login`, без секретов в attributes/logs.
2. Полная инфраструктура Compose: PostgreSQL least-privilege roles, migrator exit 0/first partitions, Kafka topics/DLQ, ingester/query, Keycloak realm/users/role-gated scope, реальный UI и business-load generator. Только предусмотренные loopback ports, health/dependency order, ограниченные ресурсы/отсутствие Docker socket.
3. L-01…L-07 и propagation: demo 25/25 + L-06 16/16 + L-07 10/10 зелёные; скрытых красных тестов нет.
4. L-08/L-09: live API с тремя трассами и реальный путь операции Keycloak/Chromium UI с деталями span/searchability; никакой подмены MSW/TestJwtIssuer/external-IdP.
5. L-10/L-11/L-12: реальные DLQ continuation/metric, PostgreSQL pause/lag/no offset loss/recovery without duplicates, security/secret scan и пятиминутная ограниченная finite load без OOM/restarts.
6. Три последовательных чистых live smoke runs на финальном коде; любое последующее исправление аннулирует их и требует повторения. Все containers/images/temporary evidence очищены согласно документации, stack оставлен в документированном целевом состоянии.
7. Корневой и demo README содержат полные проверенные инструкции startup/UI/load/API/development/diagnostic/cleanup; CLAUDE/design/plan/STATE согласованы. Зафиксированы оба git SHA — корневого и вложенного demo.
8. Финальные полные TCS reactor, demo и существующие Phase 6 UI gates зелёные. Независимые reviewer и acceptor не просто доверяют отчётам исполнителей.

Записать `agent/orchestration/reports/7-acceptance.md` с ACCEPT или CHANGES REQUIRED и доказательствами по каждому пункту. Не изменять production/docs/state, не создавать commit, не выполнять self-review и не начинать существующие фазы 7-1…7-6.
