# Задание 7-readme — полное руководство по запуску проекта/demo

## Результаты

Написать корневой `README.md` и `opentelemetry-demo/README.md` после того, как станут известны контракты и команды live stack. Корневой README — единая точка входа для всего stack; README demo посвящён трём бизнес-модулям и ссылается обратно. Обновить команды `CLAUDE.md` и design 03 там, где это необходимо для соответствия реальности.

## Необходимое содержимое

1. Диаграмма архитектуры и ровно три бизнес-сервиса/call graph; корреляция T1/T2/T3 через session/code hashes, дополнительные searchable/non-indexed annotations и политика отсутствия секретов.
2. Предусловия (для runtime достаточно Docker), рекомендуемые 4 CPU/8 GiB/10 GiB disk, необходимые loopback ports и структура/совместимый commit вложенного demo repository.
3. Настройка `.env.example` без коммита реальных секретов; холодный запуск `docker compose up --build`, health status, migrator/topic/Keycloak jobs exit 0, ожидаемый порядок запуска.
4. UI `http://localhost:8080`, вход Keycloak demo/noaccess с выбранными пользователем env values и пошаговый путь: скопировать сгенерированный session id, найти `idp.auth_session_id`, открыть `idp.login`, три timeline bars, T1/T2/T3, deep-linked span details, `otp.attempt` сохранён, но не индексируется.
5. Конфигурация/значения по умолчанию/scenario mix business generator, logs/counters/session ids, finite run, pause/resume/stop и graceful shutdown. Никаких утверждений о production benchmark.
6. Примеры API: реальный Keycloak token для reader/noaccess, query operation и ожидаемые 200/401/403; объяснить, что business tokens ≠ OIDC tokens.
7. Проверенные команды smoke/real Playwright/DLQ/PostgreSQL outage/five-minute-load с cleanup traps; ожидаемые доказательства и устранение неполадок.
8. Разработка: установить TCS starter **и parent**, TCS `mvn verify`, demo `./mvnw verify`, команды UI generate/typecheck/37 unit/6 Chromium/Lighthouse/build. Обновлять counts только по финальным принятым отчётам.
9. Просмотр PostgreSQL/Kafka/DLQ без раскрытия superuser credentials; logs/health/metrics; распространённые сбои port/auth/startup/resource.
10. Ограничения security/demo, синтетические данные, in-memory state/restarts, retention, отсутствие Docker socket, `down` против `down -v`, очистка сгенерированных артефактов.

## Правила

Документировать только реально существующие команды и поток credentials; всё непроверенное явно отметить. Не допускать секреты в git. Не отмечать 7-0 как принятую, не изменять KB, не создавать commit и не начинать существующие 7-1…7-6. Записать `agent/orchestration/reports/7-readme.md` со ссылками на файлы и проверку команд.
