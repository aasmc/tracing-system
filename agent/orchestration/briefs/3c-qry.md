# Задание 3c-qry — шаг c фазы 3 (сторона query): красные тесты A-08…A-12

## Цель

Тесты приложения query-api A-08…A-12 существуют, компилируются и **падают по правильной причине** (stub `UnsupportedOperationException` или отсутствующий bean — никогда не ошибка компиляции или случайно проходящая assertion).

## Область работ

- Модуль: `tcs-v2/tc-query-api`, тесты с именами `*IT`, full-context `@SpringBootTest` через новую meta-annotation `@QueryApiIT` (вариант модуля `@TcIntegrationTest` из tc-test-infra, повторяющий `@PersistenceIT` в tc-persistence — посмотреть его как образец, включая подход `SET ROLE tc_query` через `RoleSwitchingDataSource`/`TestRoles`, если они экспортированы tc-test-infra; если они находятся в test sources tc-persistence, сообщить вместо копирования).
- Тесты (план §5.3):
  - **A-08 `TraceAssemblerIT`** — `TraceView` для сценария IdP T2, включая resources, typed attributes, events, links; trace not found; truncation на настроенном пределе span.
  - **A-09 `AttributeSearchIT`** — разбор criteria (включая clamping с warning entries), round trip cursor (`encode`/`parse`), page limits, `NO_CRITERIA` / `TOO_MANY_CRITERIA`.
  - **A-10 `BusinessOperationServiceIT`** — операция IdP разрешается из value и из trace; operations трассы по нескольким definitions; флаги truncation; ошибки unknown definition / foreign key.
  - **A-11 `BusinessOperationPropertiesIT`** — недопустимые definitions проваливают запуск контекста (duplicate names, empty keys, duplicate keys). Примечание: тестам context-failure нужен отдельный контекст — проверить, как это ожидает design (отдельный properties class на случай сбоя через `ApplicationContextRunner` допустим, если full-context IT не может это выразить; T1 предпочитает full-context, но startup failure не может выполняться внутри работающего контекста — решить и документировать).
  - **A-12 `QueryTimeoutIT`** — запрос, превышающий statement timeout, отображается в `QueryTimeoutException` (использовать маленький `statement-timeout` через per-class properties и запрос, который не может завершиться вовремя, например `pg_sleep` через test-only path или намеренно крошечный timeout на реальном search — сохранить детерминизм, никаких sleeps самого тестового потока).
- Seeding: записывать тестовые данные через реальный writer фазы 2 (bean `SpanBatchWriter`) + `IngestBatchBuilder` из test-jar tc-persistence со значениями `IdpScenario`; partitions через `TestPartitions`. Уникальные данные на тест (`TestIds`, T8).
- Stubs: интерфейсам ваших сервисов 3a-qry нужны stub beans, выбрасывающие `UnsupportedOperationException`, чтобы контекст запускался, — одна config `StubServices`, явно отмеченная для удаления на шаге d.
- Вне области работ: производственные реализации (шаг d), REST layer (фаза 5).

## Контракты

- `agent/design-v2/09-implementation-plan.md` §5.3 — колонка поведения по id является контрактом.
- `agent/design-v2/03-low-level-design.md` §4 — ожидаемое содержимое `TraceView`, правила clamping, семантика cursor, limits и error codes.
- `IdpScenario` (test-jar tc-domain) для T1/T2/T3; ваши собственные типы API 3a-qry.

## Правила

- T1–T13 (план §0.3); `CONVENTIONS.md`; `CLAUDE.md` (русские comments, `given_when_then`, обычный `@DisplayName`).
- `mvn spotless:apply`; проверка: `cd tcs-v2 && mvn verify -pl tc-query-api -am` — ожидается BUILD FAILURE от красных тестов; зафиксировать причину красного состояния по классам.

## Отчёт

Записать `agent/orchestration/reports/3c-qry.md` по шаблону, вернуть дословно. Одна строка на test class с его причиной красного состояния. Ограничение: ~50 строк.
