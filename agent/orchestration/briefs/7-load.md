# Задание 7-load — генератор бизнес-нагрузки фазы 7-0, сначала красный L-06

## Область работ

Владеть только `deploy/demo/load-generator/*.py` (реализация/тесты); в этом пакете не изменять его Dockerfile/Compose entry, demo Java, UI, KB или README.

1. Сначала написать **красные тесты L-06 unittest** с детерминированным fake HTTP transport: полные трёхзапросные workflows, выбор/mix сценариев, уникальные synthetic users/sessions, ограниченные workers/in-flight requests, per-request timeout, ограниченные exponential retries только для network/5xx, отсутствие blind business-4xx retries, abandonment неоднозначного single-use step, jittered think time, graceful SIGTERM и finite duration. Доказать, что генерируются бизнес-операции, а не изолированный endpoint spam.
2. Реализовать stdlib-only `load_generator.py`: по умолчанию 1 operation/s, 2 workers, 50 users; 80 % complete success, 10 % invalid-OTP bounded retry/completion-or-abandon, 5 % bad-password с последующим исправленным new login, 5 % expired/invalid second-factor/token workflow. Environment controls `LOAD_RATE`, `LOAD_WORKERS`, `LOAD_USERS`, `LOAD_DURATION`, `LOAD_SEED`, base URL и request timeouts.
3. Генератор не отправляет traceparent в top-level calls. Он никогда не логирует passwords/OTPs/raw codes/tokens. Structured counters/logs могут выводить successful session ids и scenario/latency/error counts для копирования в UI. Корректно обрабатывать SIGTERM и ясно сообщать finite-run totals/nonzero failure policy.
4. Проверять все границы конфигурации и быстро завершаться с полезными сообщениями. Никаких third-party packages, threads without joins, fixed-sleep correctness assertions или unbounded queues.

## Проверка/отчёт

- Зафиксировать точные причины красного L-06 до реализации, затем запустить `python3 -m unittest` (или стандартное stdlib discovery) до зелёного состояния, а также ограниченный finite smoke против fake/local server без открытия внешних портов.
- Записать корневой `agent/orchestration/reports/7-load.md` с API/env contract, test counts и зависимостями live Compose. Вернуть дословно. Никаких commit/KB/README/фаз 7-1…7-6.
