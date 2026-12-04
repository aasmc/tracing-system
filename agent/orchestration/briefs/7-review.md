# Задание 7-review — независимое полное ревью demo

Независимое ревью только для чтения фазы 7-0 после live-пакета. Проверить и корневой репозиторий, и вложенный `opentelemetry-demo`; не изменять и не пересобирать, пока оркестратор выполняет проверку.

Сверить фактический код и live-доказательства с планом 7-0/L-01…L-12:

- ровно три бизнес-модуля, реальный starter/Kafka export, W3C propagation и типизированные annotations/searchability/correlation без утечки секретов;
- ограниченные state/threading/transactions, timeout/error mapping и корректность бизнес-процессов;
- Compose health/dependency/order, clean-image builds, внутренний JWKS + публичный issuer/audience, role-gated Keycloak demo/noaccess, CORS и ports/networks/resource limits;
- семантика workflow load generator, ограниченные retries/concurrency/shutdown и учёт ошибок;
- verifier/browser tests доказывают фактическое содержимое, а не только health/score/status; cleanup traps и отсутствие ложноположительных результатов от stale containers/data;
- DLQ headers/continuation/metrics, outage/lag/offset/recovery/idempotence, проверки finite-load и доказательства трёх запусков на финальных SHA;
- команды README реальны и полны; никаких утверждений о внешних benchmarks/невыполненных проверках;
- русские комментарии/DisplayName, constructor injection, named JDBC, text blocks и гигиена артефактов.

Вернуть APPROVE или CHANGES REQUIRED с severity, точными paths/lines и пробелами в live-доказательствах. Оркестратор сохраняет вердикт и выдаёт исправления. Никакой самоприёмки, commit, README/KB или реализации существующих 7-1…7-6.
