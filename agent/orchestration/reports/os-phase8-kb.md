# OS Phase 8.2 — OpenSearch knowledge base

## Статус

**DONE**

Обновлён автономный документ `docs/knowledge-base/index.html` по состоянию кода на commit `00f2a07`. Дата в footer — 9 декабря 2026. Коммиты не создавались.

## Что изменено

Прежнее содержимое страницы заменено на русскоязычную OpenSearch-only документацию. Верхние разделы:

- обзор системы и сквозной OTLP → Kafka → OpenSearch → REST flow;
- `otlp-kafka-export-tracing-starter`;
- `tc-domain`;
- `tc-persistence`;
- `tc-opensearch`;
- `tc-opensearch-migrator`;
- `tc-test-infra`;
- `tc-ingester`;
- `tc-query-api`;
- Compose demo и readiness.

Старые разделы PostgreSQL/JDBC/Liquibase и модули `tc-schema-changelog`/`tc-schema-migrator` удалены. В обзоре явно указано отсутствие PostgreSQL data migration и dual write. Добавлены реальные `tc-opensearch` и `tc-opensearch-migrator`.

Для модулей описаны назначение, устройство, потоки данных и, где применимо, работа с OpenSearch. Добавлены 62 проверенные ссылки `file:line` простым текстом.

## Освещённые контракты и flows

- Versioned templates, semantic compatibility checks, запрет auto-create, permanent indices, read aliases, current/next ordinary buckets; time buckets отделены от понятия sharding.
- Deterministic ordinary/important document IDs, `content_hash`, resource fan-out и freshness по `(bucket, resourceHash)`.
- NDJSON action/byte limits, deterministic create, item/shard validation, 409 только после realtime GET с тем же routing и совпадающим hash, bounded retry без транзакции/rollback.
- Один PIT и permit на бизнес-запрос, `allow_partial_pit_creation=false`, strict shards/exact totals, DELETE PIT при close.
- Distinct attribute criteria, `TraceIdCursorStream` и k-way intersection в общем PIT.
- Important registry/copies, LIVE → DELETING, fencing token, порядок attributes → spans → resources → registry, отдельный orphan-resource cleanup.
- Settings realtime GET + `seq_no`/`primary_term` CAS для create/update/delete.
- Versioned work request/pending/processed, current lease, монотонный fencing token и сохранение lease history.
- Projection merge в min UUID winner, tombstones/chains, checkpoint/generation и точная analytics без approximate cardinality.
- Прежнее мерцание important operation и фактический readiness fix: deterministic `user-000`, exact 3 traces, primary session, `important=true`, `partial=false`, services/linking и matched metadata.
- Один OpenSearch node, один primary shard и ноль replicas. Не заявлены HA, performance, production sharding/TLS/RBAC или snapshot-restore.

## Автономность и диаграммы

CSS, JavaScript и все inline SVG встроены в HTML; внешних ресурсов, CDN и сборки нет. Добавлены 9 диаграмм с caption и code-grounded steps:

1. сквозной поток;
2. starter export;
3. Bulk create/retry/409 GET;
4. PIT и k-way intersection;
5. important deletion;
6. work queue/projection merge;
7. schema provisioning;
8. ingester/resource fan-out;
9. important-operation readiness.

Анимации автоматически запускаются и повторяются только для видимых диаграмм через `IntersectionObserver` и общий `requestAnimationFrame` scheduler. Реализованы pause/resume, остановка при `visibilitychange` и вне viewport. При `prefers-reduced-motion` все диаграммы показывают осмысленное статичное overview, tokens не двигаются, кнопки анимации отключены.

## Проверки

- `git diff --check -- docs/knowledge-base/index.html` — PASS.
- HTMLParser structural check — PASS: 55 уникальных ID, 17 локальных anchors, все ссылки разрешаются, внешних ресурсов нет, 10 ожидаемых sections, 9 figures с captions/details.
- Source-reference check — PASS: все 62 уникальные `file:line` ссылки указывают на существующие файлы и допустимые строки.
- Реальный Chromium через Playwright, `file://`, desktop **1440×1000** — PASS:
  - 16 ссылок TOC кликнуты, hash и targets корректны;
  - `documentWidth = bodyWidth = innerWidth = 1440` до и после навигации;
  - auto-start, движение tokens и полный repeat цикла подтверждены;
  - pause/resume, offscreen pause и `visibilitychange` pause/resume подтверждены;
  - console errors и uncaught JS errors: **0**.
- Реальный Chromium через Playwright, mobile **390×844** — PASS:
  - 5 section/subsection anchors проверены;
  - `documentWidth = bodyWidth = innerWidth = 390` на всех проверенных positions;
  - видимая диаграмма автоматически перешла в `running`;
  - console errors и uncaught JS errors: **0**.
- Chromium с `reduced_motion='reduce'` — PASS: все 9 диаграмм `data-state=static`, tokens неподвижны, captions присутствуют, кнопки disabled, overflow отсутствует.
- Desktop/mobile screenshots визуально просмотрены; временные screenshots и browser-check script из `/tmp` удалены.

## Ограничения

Проверялась только документация и её поведение в браузере; production build/integration tests не повторялись, поскольку production code в этой задаче не менялся. Страница описывает локальную single-node demo-конфигурацию и не является эксплуатационным runbook.

В рамках задачи изменены только `docs/knowledge-base/index.html` и этот отчёт. Посторонние изменения рабочего дерева не редактировались.
