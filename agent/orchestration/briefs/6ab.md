# Задание 6ab — шаги a+b фазы 6: scaffold tc-ui, routes, API client и модель MSW

## Цель

Создать автономный npm project `tc-ui` (не Maven module) и его реальную структуру route/component/API/auth согласно design 03 §6. Пока никакого пакета реализации U-tests.

## Область работ

1. **Stack:** React 19, TypeScript 5, Vite, React Router, TanStack Query, oidc-client-ts Authorization Code + PKCE, openapi-typescript + openapi-fetch; Vitest + Testing Library, MSW и Playwright для следующего пакета. Закрепить через package-lock.json. Никакого component framework.
2. **Генерация API:** `npm run generate-api` читает закоммиченный `tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml`; сгенерированный output детерминирован. Добавить типизированный request helper для расширения `x-attr-criteria`/repeated query values вместо утверждения, что OpenAPI сгенерировал dynamic parameter.
3. **Routes/components:** `/`, `/traces/:traceId?span=`, `/operations/:definition?key=&value=` и дерево компонентов из 03 §6.2–§6.3. Создать согласованные реальные компоненты для search, waterfall/drawer и operation timeline, используя API/auth clients; подробные U assertions будут далее.
4. **Auth/config:** AuthProvider, структура OIDC login/silent-renew, runtime `/config.json` (API base, issuer, client id), структура представления 403/503. Никаких hardcoded production secrets.
5. **Тестовая модель MSW:** handlers для всех семи REST endpoints с переиспользуемыми JSON fixtures, соответствующими фактическим формам ответов R-tests (trace/resources/typed attrs/events/links, span 0/1/n, paged search/warnings, keys, definitions/operations, errors). Поведение unique/paged должно быть выразимо в U tests.
6. **Build/delivery:** Vite build, nginx SPA fallback (`try_files … /index.html`) и структура внедрения config при запуске контейнера. Добавить подходящий `.gitignore`; никаких node_modules/dist/log artifacts в git.
7. **Базовый design/accessibility:** чистый адаптивный технический UI, семантические controls/landmarks, видимый focus, доступные с клавиатуры drawer/forms, никакого внешнего UI framework. Lighthouse и bundle budgets измеряются в финальном gate, сейчас не утверждаются.

## Правила

- Перед написанием прочитать 03 §6, 06 UC-05…UC-10, канонический OpenAPI и формы ответов R-tests.
- Текст UI на русском, если технический label не понятнее на английском; доступные names должны быть стабильными для тестов.
- Не изменять backend production code и не начинать фазу 7.
- Пока никаких U-tests; существующий репозиторий остаётся нетронутым, кроме `tc-ui` и orchestration state/brief.

## Проверка/отчёт

- Запустить `npm run generate-api`, `npm run build` и доступные статические проверки (`tsc`/lint при настройке). Зафиксировать Node/npm и bundle sizes без утверждения финального gzip/Lighthouse gate.
- Записать `agent/orchestration/reports/6ab.md` по шаблону со структурой, версиями зависимостей, решениями fixture/API и точной проверкой. Вернуть дословно. Не создавать commit и не обновлять базу знаний.
