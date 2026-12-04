# Задание 6-kb — обновление базы знаний после приёмки фазы 6

Обновить только `docs/knowledge-base/index.html` согласно навыку knowledge-base и фактическому коду tc-ui.

## Содержимое

- Обзор: web UI теперь реален; удалить его статус «запланировано». Будущей остаётся только работа фазы 7 operational/E2E/performance/deployment там, где это применимо.
- Добавить верхнеуровневый раздел **tc-ui** (автономный npm project, не Maven): назначение, stack/закреплённая архитектура, runtime `/config.json`, сгенерированный client + dynamic `x-attr-criteria`, AuthProvider OIDC PKCE/silent renew, routes и основные components.
- Добавить автономные динамические flows для: search/id detection/repeated attributes → cursor pages; trace → virtualized parent-depth waterfall → deep-linked accessible drawer; trace → operation timeline → linked span; OIDC/error handling включая 403/503. Использовать фактический код, а не идеализированные пути.
- Объяснить MSW/R-shaped fixtures и что browser tests используют неизменённый App; не утверждать наличие external IdP E2E. Зафиксировать реальные gates после всех исправлений ревью: 37 Vitest, 6 Chromium tests/journeys, Lighthouse 100 с детерминированной готовностью трёх состояний, 114,573 B runtime JS+CSS gzip, Docker/nginx SPA/config smoke.
- Обновить текст OpenAPI tc-query-api фактическими nullable unions и регенерацией UI client без casts, если этого ещё нет.
- Сохранить все предыдущие контракты фаз 4/5 и storage. Сохранить автономную visible-only animation, hidden pause, reduced motion, active nav и responsive accessibility.

Footer: 3 декабря 2026, placeholder `PHASE6_COMMIT`. Проверить реальный Chromium desktop/mobile, все anchors, autoplay/full loops, offscreen/hidden pauses, reduced motion, отсутствие JS errors/overflow. Не изменять другие файлы, не создавать commit и не начинать фазу 7.
