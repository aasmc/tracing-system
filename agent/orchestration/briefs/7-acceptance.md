# Brief 7-acceptance — Phase 7-0 live demo acceptance

Verify the complete user requirement against actual code and live evidence after independent review APPROVE. Read reports `7-demo-ab`, `7-demo-c`, `7-propagation`, `7-load`, `7-infra`, `7-live`, review/rereview, README and final orchestrator checks.

## Required acceptance evidence

1. Exactly three independently executable business services with real starter, inter-service calls, additional typed annotations, W3C propagation, three correlated traces per `idp.login`, no secrets in attributes/logs.
2. Complete Compose infrastructure: PostgreSQL least-privilege roles, migrator exit 0/first partitions, Kafka topics/DLQ, ingester/query, Keycloak realm/users/role-gated scope, real UI and business-load generator. Only intended loopback ports, health/dependency order, bounded resources/no Docker socket.
3. L-01…L-07 and propagation: demo 25/25 + L-06 16/16 + L-07 10/10 green; no red tests hidden.
4. L-08/L-09: live API three traces and real Keycloak/Chromium UI operation journey with span details/searchability; no MSW/TestJwtIssuer/external-IdP substitution.
5. L-10/L-11/L-12: real DLQ continuation/metric, PostgreSQL pause/lag/no offset loss/recovery without duplicates, security/secret scan and five-minute bounded finite load/no OOM/restarts.
6. Three consecutive clean live smoke runs on the final code; any later correction invalidates and repeats them. All containers/images/temporary evidence cleaned as documented, stack left in the documented intended state.
7. Root and demo README contain complete verified startup/UI/load/API/development/diagnostic/cleanup instructions; CLAUDE/design/plan/STATE match. Root and nested demo git SHAs are both recorded.
8. Final full TCS reactor, demo and existing Phase 6 UI gates green. Independent reviewer and acceptor do not merely trust worker reports.

Write `agent/orchestration/reports/7-acceptance.md` with ACCEPT or CHANGES REQUIRED and evidence per item. Do not edit production/docs/state, commit, self-review or start existing Phase 7-1…7-6.
