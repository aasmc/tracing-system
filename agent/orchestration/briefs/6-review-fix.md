# Задание 6-review-fix — исправления UI review фазы 6

Исправить каждое замечание в `reports/6-review.md` с регрессионным покрытием; не ослаблять существующие assertions или gates.

1. **Восстановление silent renew:** протестировать renewal failure, пока пользователь остаётся на странице (без одновременного unload), последующее истечение token и видимое восстановление. Предоставить доступное действие reauthentication, которое при необходимости очищает/заменяет stale session и сохраняет return-to-path; никакого общего скрытого цикла 401. Сохранить тесты successful renewal/logout.
2. **Virtualized waterfall:** поздняя deep-linked row должна прокручиваться/рендериться/подсвечиваться и сохранять поведение drawer/deep-link. Реализовать полную клавиатурную навигацию по дереву с roving focus и прокруткой к новым сфокусированным rows (Up/Down, Home/End и соответствующие стрелки expand/collapse); добавить unit и Chromium coverage. Сохранить фактическую virtualization.
3. **Контраст placeholder:** заменить непроходящий цвет placeholder на измеренное соответствующее значение палитры; повторно запустить Lighthouse, не полагаясь только на его покрытие placeholder.
4. **Готовность Lighthouse:** перед принятием каждого score проверять final URL и детерминированное содержимое конкретного экрана: заполненные search results, ожидаемые trace/waterfall с действительно открытым dialog и ожидаемые operation timeline/bars. Gate должен падать на wrong/auth/error/empty screens. Сохранить закреплённый runner и accessibility ≥90.
5. **Точность MSW:** кодировать/декодировать cursors как base64url без padding из 32-hex trace id; никогда не раскрывать raw ids как nextCursor. ProblemDetail title равен code. Обновить fixtures/handlers/tests и сохранить production cursor pass-through.
6. **Идентичность ErrorNotice:** использовать уникальные доступные IDs (например, React useId) или прямые names для одновременных ошибок; добавить регрессию duplicate-ID/accessible-name и удалить неоднозначные E2E assertions `.first()`.

## Проверка

Зафиксировать причины красного состояния новых тестов на старом поведении. Затем запустить typecheck, все Vitest, все Playwright, Lighthouse readiness/scores, generation/build и измерение gzip. Docker smoke повторяется при изменении delivery files. Записать `agent/orchestration/reports/6-review-fix.md` с точными результатами и исправлениями. Никаких изменений backend behaviour, commit, KB или фазы 7.
