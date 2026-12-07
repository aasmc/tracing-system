# Финальная приёмка аналитики и важных трейсов — ACCEPT

**Вердикт: ACCEPT.** Все этапы плана `agent/design-v2/10-analytics-and-important-traces-plan.md` завершены. A1–A8 имеют независимые ACCEPT; A9 demo имеет infrastructure/browser APPROVE. Пользовательская документация и динамическая база знаний завершены и проверены. Блокирующих замечаний и открытых пунктов нет.

Проверены фактические отчёты, кодовые контракты и evidence, а не только чекбоксы. Reviewed HEAD перед этой записью о состоянии: `346884b`. Отдельно принят второй CI-фикс `SchedulerIT` (`b6f3397`).

## Сквозные критерии

1. **Чистый запуск и ненулевой дашборд.** Реальный `./start-demo.sh` завершился кодом 0 и readiness PASS. Он дождался healthy-стека, успешного `demo-settings-init`, проекции операций и ненулевых обычных/важных показателей; генератор продолжил работу. Evidence: `/tmp/tcs-a9-start-demo-final.log`, сводка в `A9-demo.md`.
2. **Окна и границы.** Обычные 1m/5m/15m/30m/1h, default/max 1h и отдельные important-окна подтверждены реальными API/UI. Выбор сохраняется в URL, from/to обновляются. Прямой PT2H вернул 400 `ANALYTICS_WINDOW_TOO_LARGE`; binding validation покрыт backend IT.
3. **Точные счётчики.** После остановки изолированной нагрузки API и независимый SQL совпали: traces 284, bookstore 48, all operations 15, idp.login 15; `sql_matches=true`. CTE дедуплицирует trace ID независимо от числа подходящих спанов. Evidence: `/tmp/tcs-a9-analytics-review-1796565116-51160/run.json`.
4. **Операции, а не member traces.** Аналитика читает `operation_instance`, поэтому трёхтрейсовый вход даёт одну операцию. Проекция использует versioned pending/CAS и merge; прежний Java E2E подтверждает три трейса в одной `idp.login`.
5. **Runtime-настройки и роли.** Admin создал generic-виджет без rebuild; POST/GET поля/version совпали. Повтор settings-init сохранил IDs и ничего не создал. Reader mutation вернул 403; UI скрывает settings, сервер независимо проверяет `tcs.admin`.
6. **Backfill и новые важные трейсы.** Правила `user_id=user-000` и `exception=BadGateway` создаются только через admin API. Живой стек показал success/error important stats; реальный error probe вернул 502. Бизнес-сервисы не содержат специальной классификации.
7. **После ordinary expiry.** Shortened real-wall-clock drill: обычный трейс получил 404, важный остался 200/searchable/readable, waterfall доступен, операция имеет `partial=true` с одним surviving important member. До expiry прошёл настоящий Keycloak/Chromium.
8. **После important expiry.** Для правила PT7M дождались назначенного `expires_at`: direct trace/search вернули 404, UI получил готовый пустой important-list. Registry/spans/attributes/matches/resources изменились с `1|5|19|1|3` на `0|0|0|0|0`. Evidence: `/tmp/tcs-a9-retention-review-1796565396-53372/result.json`, `timeline.jsonl`.
9. **Ошибки доступны и фильтруются.** Реальный Chromium проверил текстовое/визуальное выделение, waterfall и operation timeline. Отдельный `errorsOnly=true` без `ruleId` вернул 200: success отсутствует и в response body, и в UI, error присутствует. Оба прежних LOW закрыты, `A9-browser-review.md` — APPROVE.
10. **Eventually consistent UI без лишнего обхода.** `AnalyticsService` и operation read не вызывают `OperationLinker`; linker выполняется только фоновым projector. Dashboard использует один timed query с 15-секундным refresh и сохраняет предыдущие данные при ошибке; operation `dataAsOf` приходит из checkpoint, analytics `dataAsOf` обозначает серверный снимок. 71 UI unit и живые browser journeys зелёные.
11. **Прежняя функциональность сохранена.** Полный backend verify после A9 — BUILD SUCCESS; demo 28/28, Python 40/40, UI 71/71, typecheck/build успешны. Поиск, waterfall, OIDC, DLQ/recovery и трёхтрейсовая операция остаются подтверждёнными принятыми базовыми и A9 live-наборами.

## Проверка CI-фикса после живой приёмки

- Первый фикс разделил scheduling pool и advisory keys для partition/important maintenance.
- Второй фикс устранил недетерминированный глобальный max в `SchedulerIT`: тест ждёт покрытие уникальной точки 2043-06-01T12:29Z; ClassOrderer воспроизводит исходный CI-порядок.
- Repro раньше падал на leftover 2041 года; после фикса управляемый порядок зелёный. Полный `mvn -pl tc-ingester -am verify` дважды: 363 теста, 0 failures, JaCoCo/Spotless PASS. Независимое ревью — APPROVE (`ci-scheduler-review.md`).

## Документация и база знаний

- `A9-docs.md`: четыре README обновлены; 20 локальных ссылок проверены, 0 missing; shell syntax и `git diff --check` PASS.
- `A9-kb.md`: схема 003/004, ingest/backfill/expiry, projection/CAS/merge, analytics/read/UI и live demo документированы по фактическому коду.
- Самодостаточный HTML содержит 20 потоков и 136 текстовых шагов. Desktop/mobile Chromium: автозапуск, повтор, pause/resume, якоря, отсутствие overflow и JS-ошибок. Reduced-motion: 20 статичных итоговых кадров. Сгенерированные screenshots удалены после просмотра.

## Границы приёмки

Failover, profile-M benchmark и production deployment/Helm/Grafana/runbook не входят в объём и не объявляются выполненными. Live runners очистили собственные контейнеры/тома/сети; default-стек и его данные изолированными проверками не удалялись.

После принятых функциональных проверок изменялись только тест `SchedulerIT`, отчёты, README, HTML, план и состояние. Полные долгие live-наборы повторно не запускались для documentation-only изменений; результаты выше относятся к фактическим принятым прогонам и не выдаются за новые запуски.
