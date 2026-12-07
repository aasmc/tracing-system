# Состояние оркестрации

Последнее обновление: 2026-12-07 (MVP demo scope; heavy benchmarks and sharding excluded)

## Текущее положение

- **Автономность:** постоянное указание пользователя — выполнять весь план без ревью человека на phase gates. Независимые ревью, acceptance, тесты и коммиты остаются обязательными автоматическими проверками. Остановка возможна только при подлинном внешнем блокере или завершении плана.
- **Текущая работа:** MVP `design-v2/11-opensearch-migration-plan.md`: один экземпляр OpenSearch, один primary shard, ноль реплик, `wait_for_active_shards=1`; только логика приложения и функциональные проверки. Пользователь явно отменил нагрузочные профили, двухчасовые прогоны, sharding и production-HA gate. Tasks 0.1 и 0.2 имеют независимые APPROVE; Task 0.3 отложен. Текущий стек: server 3.10.1, `opensearch-java` 3.11.0, Jackson 3.3.0, explicit ApacheHttpClient5Transport. Постоянное правило пользователя: последние стабильные версии с точным pin после проверки. PostgreSQL demo остановлено командой `down` без удаления volumes. Следующий пакет — Phase 1 infrastructure/schema, без тяжёлых проверок.
- **Завершённый базовый объём:** функциональный план 09 принят. Phase 7-1…7-3 реализованы, независимо проверены и приняты. Полный backend — 366 тестов, демо — 28/28. Frozen-tree live `/tmp/tcs-live-functional-final-clean/` — **PASS**, L-08…L-12 и provenance зелёные. Финальная независимая приёмка — **ACCEPT** (`reports/7-functional-final.md`).
- **Завершённые этапы:** 0, S, 1, 2, 3 — через `e311d97` с ревью `53ea330`/`677be5d`; Phase 4 — `e5fa722`/`14e18c4`; Phase 5 — `268ed6a`/`57301d0`; Phase 6 — `21fef33`/`e7bb4c0`; Phase 7-0 — `8111b93`/`b3400a2`; Phase 7-1 — `257dafd`, nested `a556f9b`; Phase 7-2 — `c251de5`/`d55fa86`; Phase 7-3 — `f0032fa`/`73a4942`.
- **Исключено из текущего объёма по указанию пользователя:** Phase 7-4 failover, Phase 7-5 profile-M benchmarks и Phase 7-6 production deployment (Helm/Grafana/runbook). Их незавершённые артефакты удалены; возобновление возможно только по отдельному указанию.
- **Завершённый пакет аналитики:** A1 схема/домен → A2 настройки/security → A3/A4 important storage/read → A5/A6 operation projection/analytics → A7/A8 UI → A9 demo/docs/acceptance. Основные коммиты — от `a3f7932` до финальной приёмки A9.
- **База знаний:** содержит новые потоки аналитики, important ingest/backfill/expiry, версионной проекции и UI; 20 диаграмм проверены в desktop/mobile Chromium и reduced-motion.
- **Документация:** пользовательская документация, comments/Javadoc/DisplayName на русском; внутренние briefs/reports/STATE могут быть на английском.

## Проверка Phase 7-1…7-3

- Phase 7-1: независимое повторное ревью **APPROVE**. Пять реальных Spring-контекстов, Testcontainers Kafka/PostgreSQL, JWT и ровно три связанных трейса. Demo **28/28**, isolated clean `package` и no-cache Docker build IdP успешны.
- Phase 7-2: независимая повторная приёмка **ACCEPT**. Настоящий Collector Contrib 0.166.0 декодирует уникальную текущую запись starter; исторические записи reused Kafka исключены из false PASS.
- Phase 7-3: независимая повторная приёмка **ACCEPT**. Новый 454,207-секундный drill доказал наличие 13/34/6 до границы, запрет раннего drop, точное сохранение fresh rows, физическое удаление старой партиции и cleanup. Evidence: `/tmp/tcs-retention-drill-review-fixed/`.
- Полный `tcs-v2/mvn verify`: **BUILD SUCCESS, 366 тестов**, ноль failures/errors/skips, JaCoCo и Spotless зелёные.
- Финальный frozen-tree live `/tmp/tcs-live-functional-final-clean/`: **PASS**, L-08…L-12, 300/300 операций, lag max/final 17/0, 769 fingerprints, ноль совпадений секретов, 9/9 healthy, ноль restarts/OOM, cleanup завершён. Root/demo HEAD и source hashes идентичны start/end; evidence SHA-256 `dc8c5a89f739f638f098413bfd8aad76cfa6ca9948968e5b36f642cb4893dd9e`.
- Первый новый live `/tmp/tcs-live-functional-final` не используется как accepted evidence: функциональные проверки были PASS, но root source hash изменился при параллельном редактировании docs/KB. Ошибка процесса устранена чистым повторным прогоном, production verifier не менялся.

## Проверка Phase 7-0

- Независимое финальное ревью **APPROVE**, acceptance **ACCEPT**. Исправлены propagation, second-factor race, client binding, secret evidence и source provenance, включая fingerprints фонового генератора.
- Три cold live прогона: каждый содержит 300/300 успешных бизнес-операций, реальный Keycloak/Chromium, DLQ, PostgreSQL pause/recovery без дублей и очистку ресурсов. Объединённые наборы fingerprints — 769/771/769, совпадений сырых секретов нет.
- Demo 27/27, генератор 17/17, Compose/verifier 14/14, TCS 365 тестов, UI 37+6, Lighthouse 100/100/100, runtime JS+CSS 114 573 B gzip.
- Совместимые SHA и хеши доказательств записаны в `reports/7-execution.md`; final live evidence — `/tmp/tcs-live-phase7-complete/run{1,2,3}/`.

## Проверка Phase 6

- Независимое UI-ревью **APPROVE**, acceptance **ACCEPT**. Все шесть замечаний и residual manual-scroll tab stop исправлены.
- 37 Vitest +6 Chromium тестов, Lighthouse 100/100/100 с readiness-проверками, 114 573 B gzip, Docker/nginx smoke.
- Исправлена nullability восьми полей OpenAPI; canonical byte+semantic parity. Полный backend — 365 тестов, все 9 модулей и JaCoCo gates.

## Проверка Phase 5

- Финальное ревью **APPROVE**, acceptance **ACCEPT**. Все четыре замечания, R-03 и text-block finding закрыты.
- Полный `mvn verify`: 364 теста, все 9 модулей, ноль failures/errors/skips, все JaCoCo gates (query-api 97,0 % line / 80,8 % branch).
- R-01…R-09 проверяют REST DTO/ошибки, повторные критерии, стабильную пагинацию/warnings, TTL ключей, операции, production JWT/CORS/CIDR, реальный DB timeout, OpenAPI и replica fallback.

## Проверка Phase 4

- Финальное ревью **APPROVE**, acceptance **ACCEPT**. Все семь исходных и два повторных замечания закрыты.
- Flake gate: 10/10 последовательных прогонов по 14 M-тестов. Полный reactor — 327 тестов; tc-ingester 97,4 % line / 84,0 % branch.
- M-01…M-08 проверяют rows-before-offsets, реальный DLQ, replay, outage/recovery, missing partitions, lifecycle, scheduler/counters и отсутствие self-tracing. Асинхронные тесты используют `tc_ingester`.

## Журнал отклонений

- 2c → 04 §5.2: в link JSON нет `flags` (в доменном `SpanLink` его нет); пустое значение OTLP хранится как JSON `null`.
- Исправление соглашений (2026-12-02): Optional-параметры заменены перегрузками; field injection удалён; nullable schemaUrl аннотирован. `CONVENTIONS.md` обязателен для всех брифов.
- Ревью (2026-12-03): nullable parent с Optional-аксессором; пагинация только по trace id; `$kvlist`; микросекунды в именах партиций; запрещены субмиллисекундные DB-таймауты и integer-max limits. Подробности — план §10.6.
- Phase 4: lifecycle выполняет первое обслуживание, initial delay scheduler равен интервалу; метрики считают committed at-least-once попытки; per-table dropped counters считаются в той же locked-транзакции и увеличиваются после commit. Подробности — §10.7.
- Phase 5: OpenAPI использует `x-attr-criteria` и явные ProblemDetail/error/Warning; fallback health имеет Clock TTL и per-pool Hikari; Prometheus CIDRs настраиваются; CORS exposes Warning. Подробности — §10.8 и 03 §4.13.
- Phase 7-0: три независимых бизнес-сервиса и полный Compose; генератор выполняет полные операции; live evidence включает SHA-256 fingerprints всех секретов и source-tree hashes обоих репозиториев. Подробности — §10.10.
- Язык (2026-12-04, уточнение): пользовательская документация, комментарии, Javadoc и DisplayName пишутся на русском; внутренние промежуточные документы и оркестрация (briefs/reports/STATE/templates) могут вестись на английском, массовый перевод не требуется. Идентификаторы, пути, команды, SQL, вердикты, тестовые данные, хеши и сообщения логов/исключений остаются технически точными.

## Блокеры

- Нет для MVP. JDK 25 не заявлен официальной матрицей, но фактический Task 0.2 PASS на Java 25/Jackson 3. Производительность и production-HA явно не оцениваются в MVP.

## Реестр агентов

| Агент | Тип | Область/задача | Статус |
|---|---|---|---|
| agent-0 | coder | ingester | Phase 7-2 Collector compatibility завершена |
| agent-7 | coder | query-api | Phase 5 и nullable-контракт завершены |
| agent-9 | coder | база знаний | Разделы Phase 6 и полного демо готовы |
| agent-11 | acceptor | phase gates | Phases 3–6 и 7-0 — ACCEPT |
| agent-14 | reviewer | независимые ревью | Phases 0–5 — final APPROVE |
| agent-19 | coder | UI | Phase 6 и все исправления завершены |
| agent-20 | reviewer | UI review | Phase 6 — final APPROVE |
| agent-21 | planner | full-stack demo | План 7-0 добавлен в §9 |
| agent-22 | coder | demo | Phase 7-1 и чистая package/Docker сборка завершены |
| agent-26 | coder | инфраструктура | Phase 7-3 и усиленный retention drill завершены |
| agent-27 | coder | генератор | L-06 и генератор завершены, 17/17 с fingerprint evidence |
| agent-28 | coder | live verifier | Финальные L-08…L-12 3/3 Phase 7-0 завершены |
| agent-29 | reviewer | full demo review | Phase 7-0 — final APPROVE |
| agent-30 | coder | README/перевод | Root/demo/starter guides и языковые правила завершены |
| agent-35 | planner | failover B7 | Остановлен; production scope исключён пользователем |
| agent-36 | coder | языковые правила orchestration | Правила зафиксированы; массовый перевод внутренних reports не требуется |
| agent-37 | coder | перевод design-v2 | Все текущие design-v2 документы переведены и закоммичены |
| agent-38 | coder | design-v1 | Entry docs вычитаны на русском; архив 01…09 оставлен английским, temp files удалены |
| agent-39 | coder | failover B7 | Остановлен пользователем; незавершённые файлы удалены |
| agent-40 | coder | Helm/Grafana | Остановлен пользователем; незавершённые файлы удалены |
| agent-41 | coder | profile-M benchmarks | Остановлен пользователем; незавершённые файлы удалены |
| agent-42 | acceptor | Phase 7-2/7-3 | Повторная приёмка: ACCEPT для обеих фаз |
| agent-43 | reviewer | Phase 7-1 Java E2E | Повторное ревью: APPROVE |
